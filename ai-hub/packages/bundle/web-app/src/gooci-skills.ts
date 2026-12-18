import type { IncomingMessage, ServerResponse } from 'node:http'
import type { Principal } from './gooci-classic-pool.ts'
import type { ModelGateway } from './gooci-classic-models.ts'

type SkillInput = {
  action: string; id?: string; draft?: object; selection?: object; turnId?: string; revision?: string; input?: string
  sessionId?: string; taskId?: string; versionId?: string; payload?: object
}
export type SkillGateway = (actor: Principal, signal: AbortSignal, input: SkillInput,
  channel?: 'user' | 'model') => Promise<Response>

const employeeActions = new Set(['attach', 'artifacts', 'preview', 'download', 'pending', 'confirm', 'cancel', 'finish'])
const modelActions = new Set(['inputs', 'publish', 'query', 'propose'])
export const validSession = (value: unknown): value is string => typeof value === 'string' && /^[A-Za-z0-9_.:@-]{1,160}$/.test(value)
export const validUuid = (value: unknown): value is string => typeof value === 'string' && /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i.test(value)
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === 'object' && !Array.isArray(value)

export function goociSkills(access: string, deploymentId: string, credential: string): SkillGateway {
  const url = new URL('skills', access)
  return (actor, signal, input, channel) => {
    if (!credential || !deploymentId || actor.deploymentId !== deploymentId) throw new Error('Deployment unavailable')
    const execution = ['begin', 'run', 'finish', 'cancel'].includes(input.action)
    if (channel && !(channel === 'user' ? employeeActions : modelActions).has(input.action)) throw new Error('Invalid skill channel')
    const endpoint = channel ? new URL('skills/exchange', access) : execution ? new URL('skill-execution', access) : url
    return fetch(endpoint, {
      method: 'POST', redirect: 'error', signal,
      headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential,
        ...(channel ? { 'X-Gooci-Skill-Channel': channel } : {}) },
      body: JSON.stringify({ ...input, deploymentId, enterpriseId: actor.enterpriseId, userId: actor.userId }),
    })
  }
}

const actions = new Set(['catalog', 'mine', 'open', 'draft', 'save', 'delete', 'submit'])
export async function skillBody(req: IncomingMessage, limit: number) {
  if (req.headers['content-type']?.split(';')[0]?.trim() !== 'application/json') throw new Error('JSON required')
  let size = 0
  const parts: Buffer[] = []
  for await (const part of req) {
    if ((size += part.length) > limit) throw new Error('Too large')
    parts.push(part)
  }
  const data = JSON.parse(Buffer.concat(parts).toString('utf8'))
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('Object required')
  return data as Record<string, unknown>
}

// Authenticate the session in the employee's own worker, not just by the shape of its id.
export async function employeeExchange(req: IncomingMessage, res: ServerResponse, actor: Principal,
  skills: SkillGateway, live: () => boolean, pool: import('./gooci-classic-pool.ts').ClassicPool) {
  const reply = (status: number, data: unknown = {}) => {
    if (!live() || res.destroyed) return res.destroy()
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff' })
    res.end(JSON.stringify(data))
  }
  if (req.method !== 'POST') return reply(405)
  const stop = new AbortController()
  res.once('close', () => stop.abort())
  const signal = AbortSignal.any([stop.signal, AbortSignal.timeout(60000)])
  try {
    const body = await skillBody(req, 1500000)
    const { action, sessionId, taskId, versionId, payload } = body
    if (typeof action !== 'string' || !(employeeActions.has(action) || action === 'prepare') ||
        Object.keys(body).some(k => !['action', 'sessionId', 'taskId', 'versionId', 'payload'].includes(k))) return reply(403)
    if (!validSession(sessionId) || !record(payload)) return reply(400)
    const needsTask = ['prepare', 'attach', 'finish'].includes(action)
    if ((needsTask ? !validUuid(taskId) : taskId !== undefined) ||
        (action === 'attach' ? !validUuid(versionId) : versionId !== undefined)) return reply(400)
    let input: SkillInput
    if (action === 'prepare') {
      const ids = payload.selected
      if (Object.keys(payload).length !== 1 || !Array.isArray(ids) || !ids.length || ids.length > 8 ||
          !ids.every(validUuid) || new Set(ids.map(id => id.toLowerCase())).size !== ids.length) return reply(400)
      // Do not preload automatic instructions or return any materials to the browser.
      input = { action: 'resolve', sessionId, selection: { task: taskId, selected: ids,
        project: false, frontend: false, defaults: [], builtins: [] } }
    } else {
      if (action === 'attach' ? !Array.isArray(payload.files) || !payload.files.length || payload.files.length > 4
        : ['preview', 'download', 'confirm', 'cancel'].includes(action) ? !validUuid(payload.id)
        : Object.keys(payload).length !== 0) return reply(400)
      input = { action, sessionId, payload, ...(validUuid(taskId) ? { taskId } : {}),
        ...(validUuid(versionId) ? { versionId } : {}) }
    }
    if (!live() || res.destroyed) return res.destroy()
    const lease = await pool.acquire(actor)
    try {
      const check = await fetch(`http://127.0.0.1:${lease.channel.port}/internal/skill-session`, {
        method: 'POST', redirect: 'error', signal, headers: { 'x-classic-internal': lease.channel.secret,
          'Content-Type': 'application/json' }, body: JSON.stringify({ sessionId }),
      })
      if (check.status !== 204 || !live() || res.destroyed) return reply(403)
      const result = await skills(actor, signal, input, action === 'prepare' ? undefined : 'user')
      if (!result.ok && result.status !== 400) {
        await result.body?.cancel()
        return reply(result.status === 413 ? 413 : 403)
      }
      const data: unknown = await result.json()
      if (!result.ok) return reply(400, { message: record(data) ? data.message : undefined })
      if (!record(data)) return reply(502)
      return reply(200, action === 'prepare' ? { prepared: true, taskId } : data)
    } finally { lease.release() }
  } catch { return reply(400, { message: '智能体交换失败，请检查参数和会话后重试。' }) }
}

/** The employee route cannot forward a task resolution, identity, model URL or tool call. */
export async function employeeSkills(req: IncomingMessage, res: ServerResponse, actor: Principal,
  send: ModelGateway, skills: SkillGateway, live: () => boolean) {
  const reply = (status: number, result: unknown) => {
    if (!live() || res.destroyed) return res.destroy()
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
    res.end(JSON.stringify(result))
  }
  if (req.method !== 'POST') return reply(405, {})
  const stop = new AbortController()
  res.once('close', () => stop.abort())
  const signal = AbortSignal.any([stop.signal, AbortSignal.timeout(90000)])
  try {
    const { action, id, draft, requirement } = await skillBody(req, 1100000)
    if (!live()) return res.destroy()
    if (action === 'assist') {
      if (typeof requirement !== 'string' || !requirement.trim() || requirement.length > 4000) {
        return reply(400, { message: '请用 1–4000 字描述用途' })
      }
      const catalog = await send(actor, signal)
      if (!catalog.ok) { await catalog.body?.cancel(); return reply(403, {}) }
      const data = await catalog.json() as { enterpriseId: string; routes: string[] }
      const route = data.routes?.[0]
      if (data.enterpriseId !== actor.enterpriseId || !route || !/^(custom|deepseek-official)\/[\w.-]+$/.test(route)) {
        return reply(403, { message: '当前企业没有可用模型' })
      }
      const [provider, model] = route.split('/')
      if (!provider || !model || !live()) return reply(403, {})
      const response = await send(actor, signal, { provider, body: {
        model, stream: false, messages: [
          { role: 'system', content: '根据描述编写中文 SKILL.md 草稿。只输出 Markdown 正文，包括用途、适用条件、使用说明、所需权限、步骤和输出格式。不调用工具、不写脚本，不要求获取密钥或越权。' },
          { role: 'user', content: requirement },
        ],
      } })
      if (!response.ok) { await response.body?.cancel(); return reply(502, { message: '模型暂时不可用' }) }
      const result = await response.json() as { choices?: { message?: { content?: string } }[] }
      const text = result.choices?.[0]?.message?.content
      if (!text?.trim()) return reply(502, { message: '未生成草稿' })
      return reply(200, { text })
    }
    if (typeof action !== 'string' || !actions.has(action)) return reply(403, {})
    const input = draft && typeof draft === 'object' ? draft as Record<string, unknown> : undefined
    const result = await skills(actor, signal, { action,
      ...(typeof id === 'string' ? { id } : {}),
      ...(input ? { draft: { skill: input.skill, draftId: input.draftId, name: input.name,
        text: input.text, archive: input.archive } } : {}),
    })
    if (!result.ok && result.status !== 400) { await result.body?.cancel(); return reply(403, {}) }
    const body = await result.json() as { message?: string }
    return result.ok ? reply(200, body) : reply(400, { message: body?.message })
  } catch { return reply(400, { message: '智能体操作失败，请检查文件大小或稍后重试' }) }
}
