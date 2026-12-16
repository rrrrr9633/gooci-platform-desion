import type { IncomingMessage, ServerResponse } from 'node:http'
import type { WebRoute } from '@deepseek-ai/dsh-host-webserver'
import { CleanupFailure, ImplantError } from './gooci-cloud-launch.ts'
import { EmployeeWorkerUnavailable } from './gooci-employee-execution.ts'
import { goociEmployeeOrigin } from './gooci-employee-origin.ts'
import { goociEmployeeToken } from './gooci-employee-route.ts'
import type { createGoociEmployeeSessions } from './gooci-employee-sessions.ts'
import { PlantError, type createGoociPlants, type PlantActor } from './gooci-plant.ts'

const MAX_BODY = 4096
const PREFIX = '/gooci/plants'

function reply(res: ServerResponse, status: number, data?: unknown) {
  res.setHeader('Cache-Control', 'no-store')
  res.setHeader('Content-Type', 'application/json')
  res.setHeader('X-Content-Type-Options', 'nosniff')
  res.writeHead(status)
  res.end(data === undefined ? undefined : JSON.stringify(data))
}

function fail(res: ServerResponse, error: unknown) {
  if (error instanceof PlantError || error instanceof ImplantError) return reply(res, error.status, { message: error.message })
  const message = error instanceof Error ? error.message : '审核上线失败'
  reply(res, message.includes('implant') || message.includes('offline') ? 502 : 500, { message })
}

async function readJson(req: IncomingMessage): Promise<Record<string, unknown> | undefined> {
  if (req.headers['content-type'] !== 'application/json') return undefined
  try {
    const chunks: Buffer[] = []
    let length = 0
    for await (const chunk of req.iterator({ destroyOnReturn: false })) {
      const bytes = Buffer.from(chunk)
      length += bytes.length
      if (length > MAX_BODY) return undefined
      chunks.push(bytes)
    }
    const body: unknown = JSON.parse(Buffer.concat(chunks).toString('utf8'))
    if (!body || typeof body !== 'object' || Array.isArray(body)) return undefined
    return body as Record<string, unknown>
  } catch {
    return undefined
  }
}

function text(body: Record<string, unknown> | undefined, key: string): string | undefined {
  const value = body?.[key]
  return typeof value === 'string' ? value : undefined
}

function actorOf(sessions: ReturnType<typeof createGoociEmployeeSessions>, req: IncomingMessage): PlantActor | undefined {
  const employee = sessions.identify(goociEmployeeToken(req.headers.cookie))
  return employee ? { userId: employee.userId, deploymentId: employee.deploymentId } : undefined
}

function pathOf(req: IncomingMessage): string {
  const raw = req.url ?? PREFIX
  const cut = raw.indexOf('?')
  return cut < 0 ? raw : raw.slice(0, cut)
}

/** Employee-only plant review. Isolation and approval live here, not in the console catalog. */
export function goociPlantRoute(
  publicOrigin: string,
  sessions: ReturnType<typeof createGoociEmployeeSessions>,
  plants: ReturnType<typeof createGoociPlants>,
  personal?: (actor: PlantActor) => Promise<Awaited<ReturnType<typeof import('./gooci-personal-workspace.ts').personalWorkspace>>>,
): WebRoute {
  const origin = goociEmployeeOrigin(publicOrigin)
  // Serialize manual and chat creation together. Each waiter rechecks its own employee and ownership.
  let pending = Promise.resolve()
  function enqueue<T>(operation: () => Promise<T>): Promise<T> {
    const result = pending.then(operation)
    pending = result.then(() => undefined, () => undefined)
    return result
  }
  return {
    kind: 'prefix',
    path: PREFIX,
    async handler(req, res) {
      if (req.headers.host !== origin.host || (req.headers.origin && req.headers.origin !== origin.origin)) {
        reply(res, 403)
        return
      }
      const actor = actorOf(sessions, req)
      if (!actor) {
        reply(res, 401)
        return
      }
      const path = pathOf(req)
      try {
        if (path === `${PREFIX}/workspaces`) {
          if (!personal || req.headers.origin !== origin.origin) return reply(res, 403)
          if (req.method !== 'POST') return reply(res, 405)
          const body = await readJson(req)
          if (!body || Object.keys(body).some(key => key !== 'parts' && key !== 'name')
            || !Array.isArray(body.parts) || !body.parts.every(part => typeof part === 'string')
            || ('name' in body && typeof body.name !== 'string')) return reply(res, 400)
          try {
            const workspace = await personal(actor).catch((error: unknown) => {
              if (error instanceof EmployeeWorkerUnavailable || error instanceof CleanupFailure) throw error
              return undefined
            })
            if (!workspace || actorOf(sessions, req)?.userId !== actor.userId) return reply(res, 403)
            const parts = typeof body.name === 'string' ? await workspace.create(body.parts, body.name) : body.parts
            const path = await workspace.locate(parts)
            return reply(res, 200, { parts, children: await workspace.list(parts), path })
          } catch (error) {
            if (actorOf(sessions, req)?.userId !== actor.userId) return reply(res, 403)
            if (error instanceof EmployeeWorkerUnavailable) return reply(res, 503, { message: '个人工作区隔离环境不可用' })
            if (error instanceof CleanupFailure) {
              return error.reason === 'UNAVAILABLE' ? reply(res, 503, { message: '工作台权限核验服务不可用' }) : reply(res, 403)
            }
            return reply(res, (error as NodeJS.ErrnoException | null)?.code === 'EEXIST' ? 409 : 400)
          }
        }
        const chat = path === `${PREFIX}/develop`
        if (chat || path === PREFIX || path === `${PREFIX}/`) {
          if (!chat && req.method === 'GET') {
            reply(res, 200, { plants: await plants.list(actor) })
            return
          }
          if (req.method === 'POST') {
            const body = await readJson(req)
            if (chat && body && Object.keys(body).length === 1 && typeof body.id === 'string'
              && /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(body.id)) {
              return reply(res, 200, await plants.developmentRoot(body.id, actor))
            }
            const shortName = text(body, 'shortName')?.trim()
            if (!shortName || !/^[A-Z][A-Z0-9_]{0,31}$/.test(shortName)) {
              reply(res, 400, { message: '请输入大写英文缩写，例如 MES 或 QMS' })
              return
            }
            const intent = text(body, 'intent')
            const relational = body?.persistence === 'relational' || body?.persistence === 'postgresql17'
            if (body && 'persistence' in body && (!relational || (chat && intent !== 'create')
              || Object.keys(body).some(key => key !== 'shortName' && key !== 'persistence' && !(chat && key === 'intent')))) {
              return reply(res, 400)
            }
            if (chat && (!body || Object.keys(body).some(key => key !== 'shortName' && key !== 'intent' && key !== 'persistence')
              || (intent !== 'create' && intent !== 'open'))) return reply(res, 400)
            const appCode = `EXT_${shortName}`
            const input = { appCode, appName: shortName, ...(relational ? { persistence: 'postgresql17' as const } : {}) }
            const result = await enqueue(async () => {
              const verified = actorOf(sessions, req)
              if (!verified || verified.userId !== actor.userId || verified.deploymentId !== actor.deploymentId) {
                throw new PlantError(401, '工作台会话已失效')
              }
              if (!chat) return plants.create(verified, input)
              const candidates = (await plants.list(verified)).filter(row => row.appCode === appCode)
              if (candidates.length > 1) throw new PlantError(409, '项目缩写不唯一，请核对项目')
              const existing = candidates[0]
              if (!existing && intent === 'open') throw new PlantError(404, '未找到可开发的项目')
              const project = existing ?? await plants.create(verified, input)
              const root = await plants.developmentRoot(project.id, verified)
              if (root.appCode !== appCode) throw new PlantError(409, '工作台登记与项目不符')
              return { ...root, created: !existing }
            })
            reply(res, 200, result)
            return
          }
          res.setHeader('Allow', chat ? 'POST' : 'GET, POST')
          reply(res, 405)
          return
        }
        const rest = path.slice(PREFIX.length + 1)
        const [id, action] = rest.split('/')
        if (!id || !/^[0-9a-fA-F-]{36}$/.test(id) || rest.split('/').length > 2) {
          reply(res, 404)
          return
        }
        if (!action) {
          if (req.method !== 'GET') {
            res.setHeader('Allow', 'GET')
            reply(res, 405)
            return
          }
          reply(res, 200, await plants.get(id, actor))
          return
        }
        if (req.method !== 'POST') {
          res.setHeader('Allow', 'POST')
          reply(res, 405)
          return
        }
        if (action === 'mode') {
          const mode = text(await readJson(req), 'mode')
          if (mode !== 'temporary' && mode !== 'resident') return reply(res, 400, { message: '请选择运行模式' })
          reply(res, 200, await plants.setMode(id, actor, mode))
          return
        }
        if (action === 'submit') {
          reply(res, 200, await plants.submit(id, actor))
          return
        }
        if (action === 'withdraw') {
          reply(res, 200, await plants.withdraw(id, actor))
          return
        }
        if (action === 'review') {
          const body = await readJson(req)
          const decision = text(body, 'decision')
          if (!decision) {
            reply(res, 400, { message: '请填写审核结论' })
            return
          }
          const note = text(body, 'note')
          const version = text(body, 'version')
          reply(res, 200, await plants.review(id, actor, { decision, ...(note === undefined ? {} : { note }),
            ...(version === undefined ? {} : { version }) }))
          return
        }
        if (action === 'rollback') {
          const body = await readJson(req)
          const version = text(body, 'version')
          const updatedAt = text(body, 'updatedAt')
          if (!version || !updatedAt) { reply(res, 400); return }
          reply(res, 200, await plants.rollback(id, actor, { version, updatedAt }))
          return
        }
        if (action === 'publish') {
          const body = await readJson(req)
          const targetUrl = text(body, 'targetUrl')
          if (!targetUrl) {
            reply(res, 400, { message: '请填写上线目标地址' })
            return
          }
          reply(res, 200, await plants.publish(id, actor, { targetUrl }))
          return
        }
        if (action === 'revoke' || action === 'offline' || action === 'delete') {
          const body = await readJson(req)
          const updatedAt = text(body, 'updatedAt')
          if (!updatedAt) {
            reply(res, 400, { message: '请携带列表中显示的 updatedAt 再确认操作' })
            return
          }
          if (action === 'revoke') {
            reply(res, 200, await plants.revoke(id, actor, { updatedAt }))
          } else if (action === 'offline') {
            reply(res, 200, await plants.offline(id, actor, { updatedAt }))
          } else {
            reply(res, 200, await plants.remove(id, actor, { updatedAt }))
          }
          return
        }
        reply(res, 404)
      } catch (error) {
        fail(res, error)
      }
    },
  }
}
