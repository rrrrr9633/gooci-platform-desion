import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { join } from 'node:path'
import { setup, command } from './integration-fixtures.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'
import { dataMcp, dashboardSpec } from './analytics-fixtures.mjs'

test('browser: embedded dashboard preview keeps the bearer identity through filters, refresh and revocation', { timeout: 90000 }, async () => {
  let f, browser
  const remote = await dataMcp(), requests = [], errors = []
  const parent = createServer(async (req, res) => {
    if (req.url === '/ticket') {
      let raw = ''; for await (const chunk of req) raw += chunk
      const data = JSON.parse(raw)
      const ticket = await f.ticket(undefined, { embed_nonce: data.embed_nonce, code_challenge: data.code_challenge })
      res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(ticket.body)); return
    }
    res.setHeader('content-type', 'text/html')
    res.end(`<!doctype html><iframe title="DSH" allow="fullscreen" style="width:100%;height:1000px" src="${f.app.url}/embed/${f.integration.clientId}?parent_origin=${encodeURIComponent(origin)}"></iframe><script>
      addEventListener('message', async event => {
        if (event.origin !== ${JSON.stringify(f.app.url)} || event.source !== document.querySelector('iframe').contentWindow || event.data.type !== 'dsh:ready') return;
        const ticket = await fetch('/ticket', { method: 'POST', body: JSON.stringify(event.data) }).then(r => r.json());
        event.source.postMessage({ type: 'dsh:ticket', ticket: ticket.ticket, embed_nonce: event.data.embed_nonce }, event.origin);
      });</script>`)
  })
  await new Promise(resolve => parent.listen(0, resolve))
  const origin = 'http://localhost:' + parent.address().port
  const ok = async (path, body) => {
    const r = await f.admin.request(path, 'POST', body)
    assert.equal(r.status, 200, r.text); return r.body
  }
  try {
    f = await setup(origin)
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_EMBED_PREVIEW' }))
    const mcp = await command(f.admin, 'mcp.save', { tenantId: f.tenantId, name: '预览测试数据', serverName: 'preview', url: remote.url, transport: 'streamable-http' })
    const source = await ok('/gooci/analytics/sources?tenantId=' + f.tenantId, { name: '嵌入库存', config: { kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } } } })
    const solution = await ok('/gooci/analytics/solutions?tenantId=' + f.tenantId, { sourceId: source.id, name: '嵌入分析' })
    await ok('/gooci/analytics/roles?tenantId=' + f.tenantId, { roleId: f.tenantId + ':member', solutionVersionId: solution.id, actions: ['source:explore', 'dataset:author', 'dataset:execute-bound', 'artifact:create', 'artifact:edit', 'artifact:view'] })
    await ok('/gooci/integrations', { ...f.payload, solutions: [f.solution.id, solution.id] })
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', args: ['--test-third-party-cookie-phaseout'] })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1100 }, locale: 'zh-CN' }), page = await context.newPage()
    page.on('pageerror', error => errors.push(error.message))
    page.on('request', request => {
      if (/\/gooci\/(analytics|artifacts)\//.test(new URL(request.url()).pathname)) requests.push({ path: new URL(request.url()).pathname, bearer: request.headers().authorization?.startsWith('Bearer '), cookie: Boolean(request.headers().cookie) })
    })
    await page.goto(origin)
    const frame = page.frameLocator('iframe[title="DSH"]')
    await frame.getByRole('button', { name: '应用', exact: true }).waitFor()
    const embedded = page.frames().find(frame => frame.url().includes('/embed/'))
    const spec = dashboardSpec('', '嵌入库存预览')
    spec.presentation = { mode: 'industrial', width: 1920, height: 1080 }
    spec.filters = [{ id: 'minimum', label: '最低库存', type: 'number', default: 0 }]
    spec.datasets[0].parameterBindings = { min: { filterId: 'minimum' } }
    spec.widgets = [{ id: 'rows', title: '库存明细', component: { type: 'table', version: '1' }, datasetId: 'stock', layout: { x: 0, y: 0, w: 24, h: 10 } }]
    const saved = await embedded.evaluate(async ({ solution, source, spec }) => {
      const post = async (path, body) => { const r = await fetch('/gooci/analytics/' + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }); const d = await r.json(); if (!r.ok) throw Error(d.message); return d }
      const dataset = await post('datasets', { solutionVersionId: solution.id, sourceVersionId: source.currentVersionId, name: '库存明细', queryDefinition: { kind: 'sql', sql: 'SELECT item,qty FROM inventory WHERE qty >= :min', parameterSchema: { min: { type: 'integer', default: 0 } } }, semantics: { description: '当前库存', confirmed: true } })
      spec.datasets[0].datasetVersionId = dataset.id
      const artifact = await post('artifacts', { solutionVersionId: solution.id, spec })
      return { userId: (await fetch('/auth/me').then(r => r.json())).user.userId, artifactId: artifact.id }
    }, { solution, source, spec })
    await frame.getByRole('button', { name: '应用', exact: true }).click()
    await frame.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await frame.getByRole('tab', { name: '产物中心', exact: true }).click()
    await frame.getByRole('button', { name: '查看大屏', exact: true }).click()
    const preview = frame.frameLocator('iframe[title="大屏预览"]')
    await preview.getByRole('heading', { name: '嵌入库存预览', exact: true }).waitFor({ timeout: 10000 })
    const canvas = preview.frameLocator('.gd-canvas')
    await canvas.getByRole('cell', { name: 'B', exact: true }).waitFor()
    assert.equal((await context.cookies(f.app.url)).length, 0, 'preview works without cookies')
    assert.equal(await frame.getByRole('link', { name: '独立预览', exact: true }).count(), 0, 'embedded preview must not navigate into a cookie-authenticated tab')
    const [name, value] = f.admin.cookie.split('='); await context.addCookies([{ name, value, url: f.app.url }])
    await preview.getByLabel('最低库存', { exact: true }).fill('6')
    await preview.getByLabel('最低库存', { exact: true }).press('Tab')
    await canvas.getByRole('cell', { name: 'B', exact: true }).waitFor({ state: 'detached' })
    await preview.getByRole('button', { name: '刷新数据', exact: true }).click()
    await preview.getByRole('status').filter({ hasText: '数据已更新' }).waitFor()
    assert.equal(await canvas.locator('tbody tr').count(), 1)
    assert.ok(requests.some(r => r.path.endsWith('/query')))
    assert.ok(requests.every(r => r.bearer && !r.cookie), JSON.stringify(requests))
    assert.deepEqual(errors, [])
    await command(f.admin, 'member.update', { tenantId: f.tenantId, userId: saved.userId, disabled: true })
    await preview.getByRole('button', { name: '刷新数据', exact: true }).click()
    await preview.getByRole('heading', { name: '大屏不可访问', exact: true }).waitFor()
    assert.equal(await preview.locator('.gd-canvas').count(), 0, 'revocation clears previously displayed business data')
  } finally {
    await browser?.close(); await f?.close(); await remote.close()
    await new Promise(resolve => { parent.close(resolve); parent.closeAllConnections() })
  }
})
