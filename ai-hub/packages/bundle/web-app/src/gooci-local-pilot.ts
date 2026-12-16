import type { WebRoute } from '@deepseek-ai/dsh-host-webserver'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'
import type { plantServices } from './gooci-plant-services.ts'
import { loadPlantStore } from './gooci-plant-store.ts'
import { isolatedPage } from './gooci-pilot-page.ts'
import type { StaticPilot } from './gooci-plant-static.ts'

type Settings = StaticPilot & {
  credential: string
  storePath: string; root: string; services: ReturnType<typeof plantServices>
}
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/
const path = '/gooci/local-pilot'
const access = 'http://127.0.0.1:8080/api/cloud-launch/access?scope=plant-runtime'
async function bounded(response: Response) {
  const reader = response.body?.getReader()
  if (!reader) return Buffer.alloc(0)
  const chunks: Uint8Array[] = []
  let size = 0
  for (;;) {
    const { done, value } = await reader.read()
    if (done) return Buffer.concat(chunks)
    size += value.length
    if (size > 4 * 1024 * 1024) {
      await reader.cancel()
      throw new Error('Response too large')
    }
    chunks.push(value)
  }
}

/** Only the authenticated server can create a page. Each resource has its own authorization and runtime lease. */
export function pilotRoute(settings: Settings, send: typeof fetch = fetch) {
  const { projectId, deploymentId, enterpriseId, appCode, credential, services, root, storePath } = settings
  if (!uuid.test(projectId) || !uuid.test(deploymentId) || !enterpriseId.trim() || !credential
    || !/^EXT_[A-Z0-9_]{1,32}$/.test(appCode) || appCode.startsWith('EXT_YANWEI_')) throw new Error('Invalid pilot')
  const pages = new Set<() => void>()
  async function authorize(proof: { ticket: string } | { lease: string }, signal: AbortSignal) {
    const receipt = await send(access, { method: 'POST', redirect: 'error', signal,
      headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential },
      body: JSON.stringify({ deploymentId, projectId, ...proof }) })
    if (!receipt.ok) { await receipt.body?.cancel(); return }
    const envelope = JSON.parse((await bounded(receipt)).toString()) as { code: number; data: Record<string, string> }
    const grant = envelope.data
    if (envelope.code !== 0 || grant?.deploymentId !== deploymentId || grant.enterpriseId !== enterpriseId
      || grant.projectId !== projectId || grant.appCode !== appCode || !grant.userId?.trim() || !grant.authorId?.trim()
      || !grant.lease || !uuid.test(grant.lease)) return
    const rows = (await loadPlantStore(storePath)).filter(row => row.id === projectId)
    const p = rows[0]
    if (rows.length !== 1 || !p || p.appCode !== appCode || p.authorId !== grant.authorId
      || p.deploymentId !== deploymentId || p.status !== 'planted'
      || p.sandboxRel !== `.gooci-plants/${projectId}` || p.entryPath !== `/workbench/ext/${appCode}`
      || p.targetUrl !== `http://127.0.0.1:8888${path}/${projectId}/`) return
    if (p.staticRelease) {
      if (p.mode === 'resident' || !p.fingerprint || !p.reviewerId) return
    } else if (p.mode !== 'resident' || !services.isPilot(p)) return
    return { plant: p, lease: grant.lease, user: grant.userId }
  }
  const route: WebRoute = {
    kind: 'exact', path,
    async handler(req, res) {
      const reply = (status: number, text = '') => {
        if (res.destroyed || res.headersSent) return
        res.writeHead(status, { 'Cache-Control': 'no-store', 'Content-Type': 'text/plain; charset=utf-8',
          'Content-Security-Policy': "default-src 'none'; sandbox", 'X-Content-Type-Options': 'nosniff' })
        res.end(text)
      }
      if (req.method !== 'POST' || req.url !== path || req.headers.host !== '127.0.0.1:8888'
        || req.headers.origin || req.headers.cookie || req.headers.authorization || req.headers['sec-fetch-site']
        || req.headers['content-type'] !== 'application/json' || !(Number(req.headers['content-length']) <= 128)) return reply(403)
      try {
        let raw = ''
        for await (const chunk of req.iterator({ destroyOnReturn: false })) {
          raw += String(chunk)
          if (raw.length > 128) return reply(400)
        }
        const item = JSON.parse(raw) as Record<string, unknown>
        if (Object.keys(item).length !== 1 || typeof item.ticket !== 'string' || !uuid.test(item.ticket)) return reply(403)
        const initial = await authorize({ ticket: item.ticket }, AbortSignal.timeout(8000))
        if (!initial || res.destroyed) return reply(403)
        const page = await isolatedPage(async (request, response, resource, mime, body) => {
          const abort = new AbortController()
          const signal = AbortSignal.any([abort.signal, AbortSignal.timeout(35000)])
          response.once('close', () => abort.abort())
          const check = async () => {
            const current = await authorize({ lease: initial.lease }, signal)
            signal.throwIfAborted()
            return current && current.user === initial.user && current.lease === initial.lease
              && current.plant.authorId === initial.plant.authorId && current.plant.updatedAt === initial.plant.updatedAt
              && current.plant.staticRelease?.version === initial.plant.staticRelease?.version
          }
          if (!await check()) { response.writeHead(403); response.end(); return }
          const plant = initial.plant
          if (plant.staticRelease) {
            if (!plant.fingerprint || !plant.reviewerId) { response.writeHead(403); response.end(); return }
            const { staticFile } = await import('./gooci-plant-static.ts')
            const release = { version: plant.staticRelease.version, fingerprint: plant.fingerprint }
            if (resource.startsWith('/api/')) {
              const declaration = await staticFile(storePath, plant, release, '@form', settings)
              if (!declaration) { response.writeHead(404); response.end(); return }
              // Only the host selects the business approver; neither the code reviewer nor the client does.
              const reviewer = settings.formReviewerId
              if (!reviewer?.trim()) { response.writeHead(403); response.end(); return }
              const { formRequest } = await import('./gooci-form-runtime.ts')
              const { PlantError } = await import('./gooci-plant-sandbox.ts')
              if (!await check() || signal.aborted) { response.writeHead(403); response.end(); return }
              try {
                const result = formRequest(`${storePath}.forms`, {
                  enterpriseId, deploymentId, appCode, projectId, version: release.version, user: initial.user, reviewer,
                }, JSON.parse(declaration.toString()), request.method ?? '', resource, body && JSON.parse(body.toString()))
                response.writeHead(200, { 'Content-Type': 'application/json' })
                response.end(JSON.stringify(result))
              } catch (error) {
                response.writeHead(error instanceof PlantError ? error.status : 503)
                response.end()
              }
              return
            }
            if (request.method !== 'GET') { response.writeHead(404); response.end(); return }
            const data = await staticFile(storePath, plant, release, resource, settings)
            if (!data) { response.writeHead(404); response.end(); return }
            if (!await check()) { response.writeHead(403); response.end(); return }
            response.writeHead(200, { 'Content-Type': mime, 'Content-Length': data.length })
            response.end(data)
            return
          }
          await services.withRuntime(plant, root, async () => {
            const origin = await services.pilotOrigin(plant)
            const ready = AbortSignal.any([signal, AbortSignal.timeout(10000)])
            for (;;) {
              ready.throwIfAborted()
              const test = await send(`${origin}/healthz`, { redirect: 'error', signal: ready }).catch(() => undefined)
              await test?.body?.cancel()
              if (test?.status === 200) break
              await delay(250, undefined, { signal: ready })
            }
            if (await services.pilotOrigin(plant) !== origin || !await check()) {
              response.writeHead(403); response.end(); return
            }
            const upstream = await send(origin + resource, { signal, redirect: 'error', method: request.method!,
              ...(body ? { body: new Uint8Array(body), headers: { 'Content-Type': 'application/json' } } : {}) })
            const bytes = await bounded(upstream)
            signal.throwIfAborted()
            const done = once(response, 'finish', { signal })
            response.writeHead(upstream.status, { 'Content-Type': mime })
            response.end(bytes)
            await done
          })
        })
        pages.add(page.close)
        setTimeout(() => pages.delete(page.close), 300000).unref()
        reply(200, page.url)
      } catch { reply(503) }
    },
  }
  return Object.assign(route, { dispose() { for (const close of pages) close(); pages.clear() } })
}
