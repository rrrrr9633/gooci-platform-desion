import { readFile } from 'node:fs/promises'
import { HttpError, json, readJson } from '@gooci/dsh-auth-plugin/http'
import { StoreAccessError } from '@gooci/dsh-storage'
import { CAPABILITIES, COMPONENTS } from '@gooci/dsh-analytics-core'
import { dashboardApplication, creationCapabilities } from './application.mjs'
import { AnalyticsService } from './service.mjs'
import { canvasDocument } from './canvas-document.mjs'

export const name = 'gooci-analytics-host'
export const inject = ['goociAuth', 'goociAccessControl', 'goociAnalyticsStore', 'goociApps']
export async function apply(ctx) {
  ctx.effect(() => ctx.goociApps.register(dashboardApplication))
  const auth = ctx.goociAuth, service = new AnalyticsService(ctx.goociAccessControl, ctx.goociAnalyticsStore), disposers = []
  const assets = Object.fromEntries(await Promise.all(['client.css', 'player.js', 'player.html'].map(async file => [file, await readFile(new URL(file, import.meta.url), 'utf8')])))
  // Escape '<' because the trusted player is also serialized into an embed srcdoc.
  assets['player.js'] = 'const goociCanvasDocument = ' + JSON.stringify(await canvasDocument()).replace(/</g, '\\u003c') + ';\n' + assets['player.js']
  const route = (method, pattern, handler) => disposers.push(auth.route(method, pattern, async event => {
    const controller = new AbortController(), cancel = () => controller.abort()
    event.response.on('close', cancel)
    const session = await auth.authenticate(event.request)
    if (!session) throw new HttpError(401, 'AUTH_REQUIRED', '请重新登录。')
    const untrack = auth.track(session, cancel)
    try {
      const result = await handler({ ...event, signal: controller.signal })
      if (result !== undefined) {
        if (!await auth.authenticate(event.request)) throw new HttpError(401, 'AUTH_REQUIRED', '登录已失效，请重新登录。')
        controller.signal.throwIfAborted()
        json(event.response, 200, result, { 'cache-control': 'no-store' })
      }
    } catch (error) {
      if (error instanceof StoreAccessError) throw new HttpError(error.status, error.code, error.message)
      if (error instanceof HttpError) throw error
      if (controller.signal.aborted) throw new HttpError(408, 'REQUEST_CANCELLED', '请求已取消。')
      ctx.logger.error('Analytics request failed', { code: error.code ?? error.name, frames: error.stack?.split('\n').slice(1, 5) })
      throw new HttpError(500, 'ANALYTICS_ERROR', '分析操作失败，请检查配置或稍后重试。')
    } finally { untrack(); event.response.off('close', cancel) }
  }))
  const managed = handler => async e => {
    const tenantId = e.url.searchParams.get('tenantId') || e.principal.tenantId
    // Check the original authenticated identity before deriving a tenant scope.
    // Platform admins can configure a tenant without joining it as a member.
    await service.store.rbacRead(e.principal, 'tenant', { tenantId })
    return handler({ ...e, principal: { ...e.principal, tenantId } })
  }
  const body = async e => ({ ...await readJson(e.request, 524288), signal: e.signal })
  route('GET', /^\/gooci\/analytics\/bootstrap$/, async ({ principal }) => {
    const snapshot = await service.authority.snapshot(principal)
    return { platform: snapshot.platform, creationCapabilities, capabilities: CAPABILITIES, components: COMPONENTS, solutions: snapshot.solutions.filter(s => s.manifest.analytics && s.tenantId === principal.tenantId).map(s => ({ id: s.id, name: s.name, available: s.available, capabilities: s.capabilities, sources: s.manifest.analytics.dataSources })), tenantId: principal.tenantId }
  })
  route('GET', /^\/gooci\/analytics\/sources$/, async e => e.url.searchParams.get('manage') === 'true'
    ? managed(async scoped => ({ items: await service.listSources(scoped.principal, undefined, true) }))(e)
    : { items: await service.listSources(e.principal, e.url.searchParams.get('solutionVersionId')) })
  route('GET', /^\/gooci\/analytics\/source-options$/, managed(async e => service.sourceOptions(e.principal)))
  route('POST', /^\/gooci\/analytics\/sources$/, managed(async e => service.saveSource(e.principal, await body(e))))
  route('POST', /^\/gooci\/analytics\/sources\/([^/]+)\/status$/, managed(async e => service.sourceStatus(e.principal, e.match[1], (await body(e)).disabled)))
  route('GET', /^\/gooci\/analytics\/sources\/([^/]+)\/dependencies$/, managed(async e => {
    await service.management(e.principal)
    const source = service.repo.require('source', e.principal.tenantId, e.match[1])
    return { items: service.repo.dependencies(e.principal.tenantId, source.currentVersionId) }
  }))
  route('POST', /^\/gooci\/analytics\/solutions$/, managed(async e => service.createSolution(e.principal, await body(e))))
  route('POST', /^\/gooci\/analytics\/roles$/, managed(async e => service.grantRole(e.principal, await body(e))))
  for (const [path, method] of [['catalog', 'catalog'], ['describe', 'describe'], ['datasets', 'saveDataset']]) route('POST', new RegExp('^/gooci/analytics/' + path + '$'), async e => service[method](e.principal, { ...await body(e), signal: e.signal }))
  route('POST', /^\/gooci\/analytics\/preview$/, async e => { const b = await body(e); return service.query(e.principal, { solutionVersionId: b.solutionVersionId, sourceVersionId: b.sourceVersionId, queryDefinition: b.queryDefinition, values: b.previewParameters ?? {}, runId: b.runId, operation: 'dataset:author', pageSize: 50, signal: e.signal }) })
  route('GET', /^\/gooci\/analytics\/artifacts$/, async e => ({ items: await service.listArtifacts(e.principal) }))
  route('POST', /^\/gooci\/analytics\/artifacts$/, async e => service.saveArtifact(e.principal, { ...await body(e), id: undefined }))
  route('GET', /^\/gooci\/analytics\/artifacts\/([^/]+)$/, async e => service.readArtifact(e.principal, e.match[1], e.url.searchParams.get('versionId') ?? undefined, e.url.searchParams.get('edit') === 'true'))
  route('PATCH', /^\/gooci\/analytics\/artifacts\/([^/]+)$/, async e => service.patchArtifact(e.principal, e.match[1], await body(e)))
  route('GET', /^\/gooci\/analytics\/artifacts\/([^/]+)\/versions$/, async e => ({ items: await service.versions(e.principal, e.match[1]) }))
  for (const op of ['publish', 'unpublish', 'rollback']) route('POST', new RegExp('^/gooci/analytics/artifacts/([^/]+)/' + op + '$'), async e => service.publish(e.principal, e.match[1], await body(e), op))
  for (const [op, method] of [['query', 'queryArtifact'], ['share', 'share'], ['copy', 'copy'], ['lifecycle', 'lifecycle']]) route('POST', new RegExp('^/gooci/analytics/artifacts/([^/]+)/' + op + '$'), async e => service[method](e.principal, e.match[1], { ...await body(e), signal: e.signal }))
  route('POST', /^\/gooci\/analytics\/artifacts\/([^/]+)\/validate$/, async e => service.validateArtifact(e.principal, e.match[1], (await body(e)).versionId))
  route('GET', /^\/gooci\/analytics\/runs$/, async e => ({ items: await service.runs(e.principal) }))
  route('GET', /^\/gooci\/analytics\/runs\/([^/]+)$/, async e => service.run(e.principal, e.match[1]))
  route('POST', /^\/gooci\/analytics\/runs\/([^/]+)\/cancel$/, async e => service.cancelRun(e.principal, e.match[1], await body(e)))
  route('GET', /^\/gooci\/analytics\/(client\.css|player\.js)$/, e => {
    e.response.writeHead(200, { 'content-type': e.match[1].endsWith('.css') ? 'text/css; charset=utf-8' : 'text/javascript; charset=utf-8', 'cache-control': 'no-store', 'x-content-type-options': 'nosniff' }); e.response.end(assets[e.match[1]])
  })
  route('GET', /^\/gooci\/artifacts\/([^/]+)\/view$/, async e => {
    await service.artifactAccess(e.principal, e.match[1], 'view', e.url.searchParams.get('versionId') ?? undefined)
    e.response.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'x-frame-options': 'SAMEORIGIN', 'content-security-policy': "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self'; frame-src 'self'; img-src data: blob:; frame-ancestors 'self'; base-uri 'none'; form-action 'none'" }); e.response.end(assets['player.html'])
  })
  ctx.effect(() => () => { for (const dispose of disposers) dispose(); service.close() })
  ctx.provide('goociAnalytics', service)
}
