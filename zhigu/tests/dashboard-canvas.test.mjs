import test from 'node:test'
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { createServer } from 'node:http'
import { readFile, mkdir } from 'node:fs/promises'
import { join } from 'node:path'
import { harnessRoot } from '../scripts/profile.mjs'
import { canvasDocument } from '../packages/gooci-dsh-dashboard-plugin/src/canvas-document.mjs'
import { validateSpec, patchSpec, ANALYTICS_INSTRUCTIONS } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { TOOL_SCHEMAS, dshSchema } from '../packages/gooci-dsh-dashboard-plugin/src/tool-schemas.mjs'
import { workshopSpec, workshopData } from './fixtures/workshop-dashboard.mjs'

test('presentation survives normalization/patching and rejects invalid code and dimensions', () => {
  const spec = validateSpec(workshopSpec)
  assert.equal(spec.presentation.mode, 'industrial')
  const code = patchSpec(spec, [{ op: 'replace', path: '/presentation', value: { mode: 'code', html: '<div id="value"></div>', js: 'dashboard.onData(() => {})' } }, { op: 'replace', path: '/widgets', value: [] }])
  assert.equal(code.presentation.width, 1920)
  assert.deepEqual(code.datasets, spec.datasets)
  for (const presentation of [{ mode: 'unknown' }, { mode: 'industrial', width: -1 }, { mode: 'code', html: '<p/>', js: 'const = ;' }, { mode: 'code' }]) assert.throws(() => validateSpec({ ...spec, presentation }))
  assert.throws(() => validateSpec({ ...spec, widgets: [{ ...spec.widgets[0], appearance: { variant: 'arbitrary' } }] }))
  assert.deepEqual(dshSchema(TOOL_SCHEMAS.artifact_create_draft).properties.spec.properties.presentation.properties.mode.enum, ['industrial', 'code'])
  assert.match(ANALYTICS_INSTRUCTIONS, /dashboard.onData/)
  assert.doesNotMatch(ANALYTICS_INSTRUCTIONS, /不要重新实现网页或生成静态 HTML/)
})

test('browser: industrial reference, scaled embed, free code, CSP, errors and authorization clearing', { timeout: 60000 }, async () => {
  const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
  const doc = await canvasDocument(), directory = new URL('../packages/gooci-dsh-dashboard-plugin/src/', import.meta.url)
  const player = 'const goociCanvasDocument=' + JSON.stringify(doc).replace(/</g, '\\u003c') + ';\n' + await readFile(new URL('player.js', directory), 'utf8')
  const html = await readFile(new URL('player.html', directory), 'utf8'), css = await readFile(new URL('client.css', directory), 'utf8')
  let spec = validateSpec(workshopSpec), data = structuredClone(workshopData), version = 1, forbidden = false, calls = 0, paginate = false, activeQueries = 0, maxQueries = 0
  const server = createServer(async (req, res) => {
    const path = new URL(req.url, 'http://localhost').pathname
    if (path.endsWith('/view')) { res.setHeader('content-type', 'text/html'); res.setHeader('content-security-policy', "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self'; frame-src 'self'; img-src data: blob:"); res.end(html); return }
    if (path.endsWith('/player.js')) { res.setHeader('content-type', 'text/javascript'); res.end(player); return }
    if (path.endsWith('/client.css')) { res.setHeader('content-type', 'text/css'); res.end(css); return }
    res.setHeader('content-type', 'application/json')
    if (forbidden) { res.statusCode = 403; res.end(JSON.stringify({ message: '权限已撤销' })); return }
    if (path.endsWith('/query')) {
      let raw = ''; for await (const c of req) raw += c; calls++
      activeQueries++; maxQueries = Math.max(maxQueries, activeQueries)
      await new Promise(resolve => setTimeout(resolve, 30)); activeQueries--
      const input = JSON.parse(raw), result = structuredClone(data[input.bindingId])
      if (paginate && input.bindingId === 'orders') { result.rows = result.rows.slice(input.offset, input.offset + 2); result.meta.pageSize = 2; result.meta.truncated = input.offset + 2 < 5 }
      res.end(JSON.stringify(result)); return
    }
    res.end(JSON.stringify({ artifact: {}, version: { id: 'v' + version, version, spec } }))
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' })
  try {
    const page = await browser.newPage({ viewport: { width: 1920, height: 1120 }, deviceScaleFactor: 1 }), errors = []
    page.setDefaultTimeout(10000)
    page.on('pageerror', e => errors.push(e.message))
    await page.goto(`http://127.0.0.1:${server.address().port}/gooci/artifacts/example/view`)
    const canvas = page.frameLocator('.gd-canvas')
    await canvas.getByRole('heading', { name: '车间生产看板', exact: true }).waitFor()
    await canvas.getByText('1,280', { exact: true }).first().waitFor()
    await page.getByRole('status').filter({ hasText: '数据已更新' }).waitFor()
    assert.equal(maxQueries, 2, 'the player does not flood the gateway query queue')
    assert.equal(await canvas.locator('.ind-panel').count(), 12)
    assert.equal(await page.locator('.gd-canvas').getAttribute('sandbox'), 'allow-scripts')
    await mkdir('.artifacts/visual', { recursive: true })
    await page.locator('.gd-canvas').screenshot({ path: '.artifacts/visual/workshop-reference.png' })
    paginate = true
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await canvas.getByRole('button', { name: '下一页', exact: true }).click()
    await canvas.getByRole('cell', { name: '工单C', exact: true }).waitFor()
    assert.equal(await canvas.getByRole('cell', { name: '工单A', exact: true }).count(), 0)
    await canvas.getByRole('button', { name: '上一页', exact: true }).click()
    await canvas.getByRole('cell', { name: '工单A', exact: true }).waitFor()
    for (const viewport of [{ width: 1100, height: 660 }, { width: 760, height: 520 }]) {
      await page.setViewportSize(viewport)
      const frame = page.frames().find(f => f.parentFrame())
      await frame.waitForFunction(() => document.getElementById('canvas').getBoundingClientRect().width <= innerWidth + 1)
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth && document.documentElement.scrollHeight <= innerHeight), true)
    }
    data.equipment.rows = [['空闲', 555], ['使用中', 1], ['已报废', 1]]
    data.kpi.rows[0][3] = 0.18
    spec.widgets.find(w => w.id === 'oee').appearance = { variant: 'progress', unit: '%', precision: 1, subtitle: '使用中设备占比' }; version++
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await canvas.locator('[data-widget="oee"] .ind-progress-label').filter({ hasText: '0.2%' }).waitFor()
    assert.equal(await canvas.locator('[data-widget="oee"] .ind-progress-label span').textContent(), '使用中设备占比')
    const states = await canvas.locator('[data-widget="equipment"] .ind-state').evaluateAll(nodes => nodes.map(n => [n.querySelector('h3').textContent, n.style.getPropertyValue('--accent')]))
    assert.deepEqual(states, [['空闲', '#4c8bdf'], ['使用中', '#00edb5'], ['已报废', '#ff5266']])
    spec = validateSpec({ ...spec, widgets: [], presentation: { mode: 'code', html: '<h1>自由设计</h1><strong id="value"></strong><p id="security"></p>', css: '#canvas{padding:60px}strong{font-size:80px;color:cyan}', js: `dashboard.onData(({data}) => { document.querySelector('#value').textContent = dashboard.rows(data.kpi)[0]?.output ?? '—'; }); try { parent.document.body.textContent='ESCAPE' } catch { document.querySelector('#security').textContent='isolated' } fetch('https://example.com/blocked').catch(()=>{});` } }); version++
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await canvas.getByText('1280', { exact: true }).waitFor()
    await canvas.getByText('isolated', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '刷新数据', exact: true }).count(), 1)
    assert.deepEqual(errors, [])
    assert.ok(calls >= 12)
    spec = validateSpec({ ...spec, presentation: { ...spec.presentation, js: 'throw Error("visible runtime failure")' } }); version++
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await canvas.getByRole('alert').filter({ hasText: 'visible runtime failure' }).waitFor()
    forbidden = true
    await page.getByRole('button', { name: '刷新数据', exact: true }).click()
    await page.getByRole('heading', { name: '大屏不可访问', exact: true }).waitFor()
    assert.equal(await page.locator('.gd-canvas').count(), 0)
  } finally { await browser.close(); await new Promise(resolve => server.close(resolve)) }
})
