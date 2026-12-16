import type { WebRoute } from '@deepseek-ai/dsh-host-webserver'
import { goociAccessUrl, goociEmployeeOrigin } from './gooci-employee-origin.ts'
import { goociEmployeeCookie } from './gooci-employee-route.ts'
import type { createGoociEmployeeSessions } from './gooci-employee-sessions.ts'

type RequestPool = {
  employeeOrigin: string
  deploymentId: string
  credential: string
  sessions: Pick<ReturnType<typeof createGoociEmployeeSessions>, 'identify'>
  listModules: (userId: string) => Promise<readonly string[]>
  send: typeof fetch
}

/**
 * Only the employee cookie selects a submitter. Recheck that session after the live grant lookup.
 * @param pool - Deployment and employee services shared with the employee entry route.
 * @returns A same-origin, content-only submission route; no pool history is returned.
 */
export function goociCustomRequestRoute(pool: RequestPool): WebRoute {
  const { employeeOrigin, deploymentId, credential, sessions, listModules, send } = pool
  const hubOrigin = goociEmployeeOrigin(employeeOrigin)
  const requestPool = new URL('custom-requests', goociAccessUrl(employeeOrigin))
  return {
    kind: 'exact',
    path: '/gooci/custom-requests',
    async handler(req, res) {
      const reply = (status: number) => {
        res.writeHead(status, { 'Cache-Control': 'no-store', 'Content-Type': 'application/json' })
        res.end(JSON.stringify({ submitted: status === 200 }))
      }
      if (req.method !== 'POST') return reply(405)
      if (req.headers.host !== hubOrigin.host || req.headers.origin !== hubOrigin.origin) return reply(403)
      if (req.headers['content-type'] !== 'application/json') return reply(415)
      const token = goociEmployeeCookie(req.headers)
      const actor = sessions.identify(token)
      if (!actor || !deploymentId || !credential || actor.deploymentId !== deploymentId) return reply(401)
      let content: string
      try {
        let body = ''
        req.setEncoding('utf8')
        for await (const chunk of req.iterator({ destroyOnReturn: false })) {
          body += String(chunk)
          if (body.length > 4096) return reply(413)
        }
        const input: unknown = JSON.parse(body)
        if (!input || typeof input !== 'object' || Object.keys(input).length !== 1
          || !('content' in input) || typeof input.content !== 'string'
          || !input.content.trim() || input.content.length > 200) return reply(400)
        content = input.content.trim()
      } catch {
        return reply(400)
      }
      try {
        if (!(await listModules(actor.userId)).includes('AI_HUB')) return reply(403)
        const active = sessions.identify(token)
        if (active?.userId !== actor.userId || active.deploymentId !== deploymentId) return reply(401)
        const result = await send(requestPool, {
          method: 'POST', redirect: 'error', signal: AbortSignal.timeout(10_000),
          headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential },
          body: JSON.stringify({ deploymentId, userId: actor.userId, content }),
        })
        if (result.status === 401 || result.status === 403) return reply(403)
        if (!result.ok) return reply(result.status === 409 ? 409 : 502)
        const payload: unknown = await result.json()
        if (!payload || typeof payload !== 'object' || !('code' in payload)) return reply(502)
        if (payload.code !== 0) return reply(409)
        reply('data' in payload && payload.data === true ? 200 : 502)
      } catch {
        reply(502)
      }
    },
  }
}
