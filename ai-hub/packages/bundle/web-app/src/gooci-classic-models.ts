import { createServer, type IncomingMessage } from 'node:http'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { pipeline } from 'node:stream/promises'

// Only model-facing skill exchange results. Employee downloads and task materials have separate limits.
export const maxExchangeResultBytes = 64 * 1024

async function* responseChunks(body: NonNullable<Response['body']>) {
  const reader = body.getReader()
  try {
    for (;;) {
      const chunk = await reader.read()
      if (chunk.done) return
      yield chunk.value
    }
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}
import type { Principal } from './gooci-classic-pool.ts'

export type ModelGateway = (actor: Principal, signal: AbortSignal, chat?: {
  provider: string; body: Record<string, unknown>
}) => Promise<Response>

/** Only the trusted parent knows the registered deployment and its credential. */
export function goociModels(accessUrl: string, deploymentId: string, credential: string): ModelGateway {
  const base = new URL('.', accessUrl)
  return (actor, signal, chat) => {
    if (!credential || !deploymentId || actor.deploymentId !== deploymentId) throw new Error('Deployment unavailable')
    return fetch(new URL(chat ? 'model-chat' : 'models', base), {
      method: 'POST', redirect: 'error', signal,
      headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential },
      body: JSON.stringify({ deploymentId, enterpriseId: actor.enterpriseId, userId: actor.userId, ...chat }),
    })
  }
}

const routePattern = /^(custom|deepseek-official)\/[a-zA-Z0-9._-]+$/
async function readBody(req: IncomingMessage) {
  const chunks: Buffer[] = []
  let size = 0
  for await (const chunk of req) {
    size += chunk.length
    if (size > 32 * 1024 * 1024) throw new Error('Request too large')
    chunks.push(chunk)
  }
  const body = JSON.parse(Buffer.concat(chunks).toString('utf8'))
  if (typeof body?.model !== 'string' || !Array.isArray(body.messages)) throw new Error('Invalid chat request')
  return body as Record<string, unknown>
}

/** One loopback listener per worker. Never trust an identity, URL or headers from the worker. */
export async function modelBridge(actor: Principal, send: ModelGateway) {
  const key = randomBytes(32).toString('hex')
  const projectKey = randomBytes(32).toString('hex')
  const catalog = async (signal: AbortSignal): Promise<string[]> => {
    const result = await send(actor, AbortSignal.any([signal, AbortSignal.timeout(5000)]))
    if (!result.ok) { await result.body?.cancel(); return [] }
    const data = await result.json() as { enterpriseId: string; routes: unknown }
    if (data.enterpriseId !== actor.enterpriseId || !Array.isArray(data.routes)) return []
    return [...new Set(data.routes.filter((r): r is string => typeof r === 'string' && routePattern.test(r)))]
  }
  const server = createServer(async (req, res) => {
    const controller = new AbortController()
    res.on('close', () => controller.abort())
    res.setHeader('Cache-Control', 'no-store')
    const deny = (status = 403) => {
      if (res.headersSent) return res.destroy()
      res.writeHead(status, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ error: { message: '模型不可用，请联系管理员' } }))
    }
    try {
      if (req.headers.origin) return deny()
      // Resolve only an id. The principal is fixed when this private listener is created;
      // only the parent can check the live grant, author, catalog and project state.
      const id = /^\/development-root\/([a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12})$/.exec(req.url ?? '')?.[1]
      const projectLookup = req.method === 'GET' && !!id
      if (req.method === 'POST' && ['/skill-execution', '/task-skills', '/skill-exchange', '/task-finish'].includes(req.url ?? '')) {
        if (req.headers.authorization !== `Bearer ${projectKey}` || !('skills' in send) || typeof send.skills !== 'function') return deny()
        const { skillBody, validSession, validUuid } = await import('./gooci-skills.ts')
        const { action, selection, turnId, revision, input, sessionId, taskId, versionId, payload } =
          await skillBody(req, req.url === '/skill-exchange' ? 1500000 : 65536)
        if (!validSession(sessionId)) return deny()
        const gateway = send.skills as import('./gooci-skills.ts').SkillGateway
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(action === 'run' ? 105000 : 10000)])
        let result: Response
        if (req.url === '/skill-exchange') {
          // Only the private task capability can dispatch model actions. Never proxy a channel from JSON.
          if (typeof action !== 'string' || !['inputs', 'publish', 'query', 'propose'].includes(action) ||
              !validUuid(taskId) || !validUuid(versionId) || !payload || typeof payload !== 'object' || Array.isArray(payload)) return deny()
          result = await gateway(actor, signal, { action, sessionId, taskId, versionId, payload }, 'model')
        } else if (req.url === '/task-finish') {
          if (!validUuid(taskId)) return deny()
          result = await gateway(actor, signal, { action: 'finish', sessionId, taskId, payload: {} }, 'user')
        } else if (req.url === '/task-skills' || action === 'begin') {
          if (!selection || typeof selection !== 'object' || !('task' in selection) || !validUuid(selection.task)) return deny()
          result = await gateway(actor, signal, { action: req.url === '/task-skills' ? 'resolve' : 'begin', sessionId, selection })
        } else {
          if (typeof action !== 'string' || !['run', 'cancel', 'finish'].includes(action) || !validUuid(turnId)) return deny()
          result = await gateway(actor, signal, { action, sessionId, turnId,
            ...(validUuid(revision) ? { revision } : {}), ...(typeof input === 'string' ? { input } : {}) })
        }
        if (!result.ok) { await result.body?.cancel(); return deny(result.status === 400 ? 400 : 403) }
        if (req.url === '/skill-exchange') {
          // Bound the decoded response before parsing or forwarding, even for chunked transfers.
          if (!result.body) return deny(502)
          const chunks: Uint8Array[] = []
          let size = 0
          for await (const part of responseChunks(result.body)) {
            size += part.byteLength
            if (size > maxExchangeResultBytes) return deny(413)
            chunks.push(part)
          }
          const data = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks, size)))
          if (!data || typeof data !== 'object' || Array.isArray(data)) return deny(502)
          const output = JSON.stringify(data)
          if (Buffer.byteLength(output) > maxExchangeResultBytes) return deny(413)
          res.writeHead(200, { 'Content-Type': 'application/json' })
          return res.end(output)
        }
        const data = await result.json()
        res.writeHead(200, { 'Content-Type': 'application/json' })
        return res.end(JSON.stringify(data))
      }
      if (req.headers.authorization !== `Bearer ${projectLookup ? projectKey : key}`) return deny()
      if (projectLookup && id) {
        if (!('projectRoot' in send) || typeof send.projectRoot !== 'function') return deny()
        const path: unknown = await send.projectRoot(actor, id)
        if (typeof path !== 'string' || !path) return deny()
        res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' })
        return res.end(JSON.stringify({ path }))
      }
      if (req.method === 'GET' && req.url === '/models') {
        const routes = await catalog(controller.signal)
        res.writeHead(200, { 'Content-Type': 'application/json' })
        return res.end(JSON.stringify(routes))
      }
      const provider = /^\/(custom|deepseek-official)\/chat\/completions$/.exec(req.url ?? '')?.[1]
      if (req.method !== 'POST' || !provider) return deny()
      const body = await readBody(req)
      if (!(await catalog(controller.signal)).includes(`${provider}/${body.model}`)) return deny()
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(330_000)])
      const result = await send(actor, signal, { provider, body })
      const type = body.stream ? 'text/event-stream' : 'application/json'
      if (result.status !== 200 || !result.body || result.headers.get('content-type')?.split(';')[0]?.trim() !== type) {
        await result.body?.cancel()
        return deny(result.status === 429 ? 429 : 403)
      }
      res.writeHead(200, { 'Content-Type': type })
      await pipeline(responseChunks(result.body), res, { signal })
    } catch { deny(503) }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  const address = server.address()
  if (!address || typeof address === 'string') { server.close(); throw new Error('Model bridge unavailable') }
  const routes = await catalog(new AbortController().signal).catch(() => [])
  return {
    env: { GOOCI_MODEL_PORT: String(address.port), GOOCI_MODEL_CAP: key, GOOCI_MODEL_ROUTES: JSON.stringify(routes),
      GOOCI_PROJECT_CAP: projectKey },
    close() { server.close(); server.closeAllConnections() },
  }
}
