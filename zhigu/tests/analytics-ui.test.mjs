import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, rm, mkdir } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'
import { dataMcp, dashboardSpec } from './analytics-fixtures.mjs'

test('browser: source center, resource catalog, schema editor, publication and independent player refresh', { timeout: 90000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires Chrome and Playwright'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-analytics-ui-')), password = 'analytics-ui-password', remote = await dataMcp()
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_ANALYTICS_UI' }))
    const mcp = await admin.request('/gooci/rbac/commands/mcp.save', 'POST', { name: '测试数据 MCP', serverName: 'analytics', url: remote.url, transport: 'streamable-http' }); assert.equal(mcp.status, 200, mcp.text)
    browser = await chromium.launch({ headless: true, executablePath })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'zh-CN' })
    const [name, value] = admin.cookie.split('='); await context.addCookies([{ name, value, url: app.url }])
    const page = await context.newPage(), errors = []; page.on('pageerror', e => errors.push(e.message))
    await page.goto(app.url)
    await page.getByRole('button', { name: '应用', exact: true }).click()
    await page.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    const analysisBox = await page.getByRole('button', { name: '应用', exact: true }).boundingBox(), managementBox = await page.getByRole('button', { name: '配置中心', exact: true }).boundingBox()
    const newSessionBox = await page.getByRole('button', { name: /^(新建会话|New session)$/, exact: true }).last().boundingBox()
    assert.ok(managementBox.y >= newSessionBox.y + newSessionBox.height && analysisBox.y >= managementBox.y + managementBox.height,
      'configuration center uses native navigation between New Session and Apps')
    assert.equal(await page.getByRole('button', { name: '数据分析与大屏', exact: true }).count(), 0)
    await page.getByRole('tab', { name: '数据源中心', exact: true }).click()
    await page.getByRole('button', { name: '新增 MCP 数据源' }).click()
    await page.getByRole('textbox', { name: '名称', exact: true }).fill('库存来源')
    await page.getByRole('button', { name: 'MCP 连接', exact: true }).click()
    await page.getByRole('menuitem', { name: '测试数据 MCP', exact: true }).click()
    await page.getByRole('button', { name: 'SQL 查询工具', exact: true }).click()
    await page.getByRole('menuitem').filter({ hasNotText: '请选择' }).first().click()
    await page.getByLabel('SQL 方言', { exact: true }).click()
    await page.getByRole('menuitem', { name: 'sqlite', exact: true }).click()
    await page.getByRole('checkbox', { name: '上游使用只读账号，并已隔离当前租户的数据' }).check()
    await page.getByRole('button', { name: '验证并保存', exact: true }).click()
    await page.getByRole('heading', { name: '库存来源', exact: true }).waitFor()
    // Only the underlying MCP belongs in the shared catalog; source mappings stay in this app.
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    await page.getByRole('tab', { name: '资源管理', exact: true }).click()
    const resources = page.getByRole('tabpanel', { name: '资源管理', exact: true })
    await resources.getByRole('article', { name: '测试数据 MCP', exact: true }).waitFor()
    assert.equal(await resources.getByRole('article', { name: '库存来源', exact: true }).count(), 0)
    assert.equal(await resources.getByRole('button', { name: '数据源', exact: true }).count(), 0)
    await resources.getByRole('button', { name: 'MCP', exact: true }).click()
    assert.equal(await resources.getByRole('article').count(), 1)
    await resources.getByRole('button', { name: '全部', exact: true }).click()
    await page.getByRole('button', { name: '应用', exact: true }).click()
    await page.getByRole('tab', { name: '数据源中心', exact: true }).click()
    await page.getByRole('heading', { name: '库存来源', exact: true }).waitFor()
    await page.getByRole('button', { name: '创建分析方案', exact: true }).click()
    await page.getByRole('textbox', { name: '分析方案名称', exact: true }).fill('库存通用分析')
    await page.getByRole('button', { name: '创建并绑定', exact: true }).click()
    await page.getByText('库存通用分析 · v1', { exact: true }).first().waitFor()
    const boot = (await admin.request('/gooci/analytics/bootstrap')).body, solution = boot.solutions.find(s => s.name === '库存通用分析')
    assert.ok(solution)
    const source = (await admin.request('/gooci/analytics/sources?manage=true')).body.items[0]
    const result = await admin.request('/gooci/analytics/datasets', 'POST', { name: '库存明细', solutionVersionId: solution.id, sourceVersionId: source.currentVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT item,qty FROM inventory WHERE qty >= :min', parameterSchema: { min: { type: 'integer', default: 0 } } }, semantics: { description: '每个物料的当前数量', confirmed: true } })
    assert.equal(result.status, 200, result.text)
    const spec = dashboardSpec(result.body.id)
    spec.filters = [{ id: 'minimum', label: '最低库存', type: 'number', default: 0 }]; spec.datasets[0].parameterBindings = { min: { filterId: 'minimum' } }
    spec.widgets = [{ id: 'bar', title: '物料数量', component: { type: 'bar', version: '1' }, datasetId: 'stock', encoding: { x: 'item', y: 'qty' }, layout: { x: 0, y: 0, w: 12, h: 8 } }, { id: 'detail', title: '库存明细', component: { type: 'table', version: '1' }, datasetId: 'stock', layout: { x: 12, y: 0, w: 12, h: 8 } }]
    const draft = await admin.request('/gooci/analytics/artifacts', 'POST', { solutionVersionId: solution.id, spec }); assert.equal(draft.status, 200, draft.text)
    await page.getByRole('tab', { name: '产物中心', exact: true }).click()
    await page.getByRole('button', { name: '查看大屏', exact: true }).click()
    const frame = page.frameLocator('iframe[title="大屏预览"]')
    await frame.getByRole('heading', { name: '库存概览', exact: true }).waitFor()
    await frame.getByRole('cell', { name: 'A', exact: true }).waitFor()
    await frame.getByLabel('最低库存', { exact: true }).fill('6'); await frame.getByLabel('最低库存', { exact: true }).press('Tab')
    await page.waitForFunction(() => document.querySelector('iframe')?.contentDocument?.querySelectorAll('tbody tr').length === 1)
    const editor = page.getByRole('textbox', { name: '大屏配置', exact: true }), edited = JSON.parse(await editor.inputValue()); edited.title = '库存运行看板'
    await editor.fill(JSON.stringify(edited)); await page.getByRole('button', { name: '保存为新草稿', exact: true }).click()
    await frame.getByRole('heading', { name: '库存运行看板', exact: true }).waitFor()
    await page.getByRole('button', { name: '发布此版本', exact: true }).click()
    await page.getByRole('link', { name: '打开发布链接', exact: true }).waitFor()
    await frame.getByRole('status').filter({ hasText: '已发布' }).waitFor()
    const published = await context.newPage(); published.on('pageerror', e => errors.push(e.message))
    await published.goto(app.url + '/gooci/artifacts/' + draft.body.id + '/view')
    await published.getByRole('cell', { name: 'A', exact: true }).waitFor()
    await published.getByRole('button', { name: '刷新数据', exact: true }).click()
    await published.getByRole('status').filter({ hasText: '数据已更新' }).waitFor()
    await mkdir('.artifacts/analytics', { recursive: true })
    await page.screenshot({ path: '.artifacts/analytics/center.png', fullPage: true })
    await published.screenshot({ path: '.artifacts/analytics/player.png', fullPage: true })
    await published.setViewportSize({ width: 390, height: 844 })
    assert.equal(await published.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
    assert.deepEqual(errors, [])
  } finally { await browser?.close(); await app?.close(); await remote.close(); await rm(home, { recursive: true, force: true }) }
})
