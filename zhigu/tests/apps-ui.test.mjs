import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'
import { TOOL_NAMES, CAPABILITIES } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { dataMcp } from './analytics-fixtures.mjs'

test('applications: native navigation, scoped pages, live grants/revocation, tenant switching and themes', { timeout: 180000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires Chrome and Playwright'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-apps-ui-')), password = 'apps-test-password', remote = await dataMcp()
  let app, browser
  const errors = [], pages = []
  const ok = async (actor, path, method = 'GET', body) => { const r = await actor.request(path, method, body); assert.equal(r.status, 200, path + ': ' + r.text + app.stderr()); return r.body }
  const command = (actor, name, body) => ok(actor, '/gooci/rbac/commands/' + name, 'POST', body)
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app); await ok(admin, '/auth/login', 'POST', { username: 'admin', password })
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_APPS_TEST' }))
    assert.equal((await client(app).request('/gooci/apps')).status, 401)
    assert.deepEqual((await ok(admin, '/gooci/apps')).items[0].pages.map(p => p.id), ['sources'])
    const tenantId = (await command(admin, 'tenant.create', { name: '应用测试' })).tenantId
    const otherTenant = (await command(admin, 'tenant.create', { name: '其他租户' })).tenantId
    await command(admin, 'tenant.grants', { tenantId, resources: ['preset:standard', 'tool:ask_user_question', ...TOOL_NAMES.map(n => 'tool:' + n)] })
    await command(admin, 'member.create', { tenantId, username: 'manager', password, roles: [tenantId + ':admin'] })
    const manager = client(app); await ok(manager, '/auth/login', 'POST', { username: 'manager', tenantId, password })
    const mcp = await command(manager, 'mcp.save', { name: '库存 MCP', serverName: 'apps', url: remote.url, transport: 'streamable-http' })
    const source = await ok(manager, '/gooci/analytics/sources', 'POST', { name: '库存来源', config: { kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } } } })
    const solution = await ok(manager, '/gooci/analytics/solutions', 'POST', { sourceId: source.id, name: '库存分析' })
    const authorRole = (await command(manager, 'role.create', { name: '创作者' })).id
    const viewerRole = (await command(manager, 'role.create', { name: '观看者' })).id
    const grant = (roleId, actions) => ok(manager, '/gooci/analytics/roles', 'POST', { roleId, solutionVersionId: solution.id, actions })
    await grant(authorRole, CAPABILITIES); await grant(viewerRole, ['artifact:view', 'dataset:execute-bound'])
    for (const [username, role] of [['author', authorRole], ['viewer', viewerRole], ['empty', tenantId + ':member']]) await command(manager, 'member.create', { username, password, roles: [role] })
    const viewer = client(app), author = client(app), empty = client(app)
    for (const [actor, username] of [[viewer, 'viewer'], [author, 'author'], [empty, 'empty']]) await ok(actor, '/auth/login', 'POST', { username, tenantId, password })
    assert.deepEqual((await ok(empty, '/gooci/apps')).items, [])
    assert.equal((await empty.request('/gooci/apps/dashboard')).status, 403)
    assert.equal((await viewer.request('/gooci/apps/dashboard/pages/analysis')).status, 403)
    assert.equal((await viewer.request('/gooci/analytics/sources?manage=true')).status, 403)
    assert.equal((await viewer.request('/gooci/analytics/preview', 'POST', { solutionVersionId: solution.id, sourceVersionId: source.currentVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT 1' } })).status, 403)
    assert.deepEqual((await ok(viewer, '/gooci/apps/dashboard/pages/artifacts')).items[0].pages.map(p => p.id), ['artifacts'])
    assert.deepEqual((await ok(manager, '/gooci/apps')).items[0].pages.map(p => p.id), ['sources'], 'tenant management does not imply authoring permission')
    browser = await chromium.launch({ headless: true, executablePath })
    await mkdir('.artifacts/apps', { recursive: true })
    const openPage = async actor => {
      const context = await browser.newContext({ viewport: { width: 1440, height: 960 }, locale: 'zh-CN', colorScheme: 'light', reducedMotion: 'reduce' })
      const [name, value] = actor.cookie.split('='); await context.addCookies([{ name, value, url: app.url }])
      const page = await context.newPage(); pages.push(page); page.on('pageerror', error => errors.push(error.message)); await page.goto(app.url)
      await page.locator('.gooci-logo--hero').waitFor()
      await page.waitForResponse(r => new URL(r.url()).pathname === '/gooci/apps' && r.status() === 200)
      return page
    }
    const emptyPage = await openPage(empty)
    assert.equal(await emptyPage.getByRole('button', { name: '应用', exact: true }).count(), 0)
    assert.equal(await emptyPage.getByRole('button', { name: '数据分析与大屏', exact: true }).count(), 0)
    const managerPage = await openPage(manager)
    await managerPage.getByRole('button', { name: '应用', exact: true }).click()
    await managerPage.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    assert.equal(await managerPage.getByRole('button', { name: '大屏管理租户', exact: true }).count(), 0)
    assert.equal((await manager.request('/gooci/analytics/sources?manage=true&tenantId=' + otherTenant)).status, 403)
    await managerPage.getByRole('button', { name: '授权分析方案', exact: true }).click()
    await managerPage.getByRole('menuitem', { name: '库存分析 · v1', exact: true }).click()
    await managerPage.getByRole('button', { name: '角色', exact: true }).click()
    await managerPage.getByRole('menuitem', { name: '观看者', exact: true }).click()
    await managerPage.getByRole('button', { name: '只读观看能力', exact: true }).click()
    await managerPage.getByRole('button', { name: '保存角色授权', exact: true }).click()
    await managerPage.getByRole('status').filter({ hasText: '角色分析能力已更新' }).waitFor()
    assert.equal(await managerPage.getByRole('tab').count(), 1, 'managers can grant a solution they cannot personally use')
    await managerPage.screenshot({ path: '.artifacts/apps/manager-light.png' })
    const adminPage = await openPage(admin)
    await adminPage.getByRole('button', { name: '应用', exact: true }).click()
    await adminPage.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await adminPage.getByRole('button', { name: '大屏管理租户', exact: true }).click()
    await adminPage.getByRole('menuitem', { name: '应用测试', exact: true }).click()
    await adminPage.getByRole('heading', { name: '库存来源', exact: true }).waitFor()
    await adminPage.getByRole('button', { name: '授权分析方案', exact: true }).click()
    await adminPage.getByRole('menuitem', { name: '库存分析 · v1', exact: true }).waitFor()
    await adminPage.keyboard.press('Escape')
    await adminPage.screenshot({ path: '.artifacts/apps/platform-tenant.png' })
    const authorPage = await openPage(author)
    await authorPage.getByRole('button', { name: '应用', exact: true }).click()
    await authorPage.getByRole('button', { name: '打开AI 大屏', exact: true }).waitFor()
    await authorPage.screenshot({ path: '.artifacts/apps/catalog-light.png' })
    const light = await authorPage.locator('.gooci-apps-card').evaluate(el => getComputedStyle(el).color)
    await authorPage.emulateMedia({ colorScheme: 'dark' })
    await authorPage.waitForFunction(color => getComputedStyle(document.querySelector('.gooci-apps-card')).color !== color, light)
    await authorPage.screenshot({ path: '.artifacts/apps/catalog-dark.png' })
    await authorPage.emulateMedia({ colorScheme: 'light' })
    await authorPage.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await authorPage.getByRole('tab', { name: 'AI 分析生成', exact: true }).waitFor()
    assert.equal(await authorPage.getByRole('tab', { name: 'AI 分析生成', exact: true }).getAttribute('aria-selected'), 'true')
    assert.equal(await authorPage.getByRole('tab', { name: '数据源中心', exact: true }).count(), 0)
    await authorPage.getByRole('textbox', { name: '描述你的分析目标', exact: true }).waitFor()
    await authorPage.screenshot({ path: '.artifacts/apps/author-light.png' })
    const viewerPage = await openPage(viewer)
    await viewerPage.getByRole('button', { name: '应用', exact: true }).click()
    await viewerPage.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await viewerPage.getByRole('tab', { name: '产物中心', exact: true }).waitFor()
    assert.equal(await viewerPage.getByRole('tab').count(), 1)
    assert.equal(await viewerPage.getByRole('tab', { name: '产物中心', exact: true }).getAttribute('aria-selected'), 'true')
    assert.equal(await viewerPage.getByRole('button', { name: '开始 AI 分析', exact: true }).count(), 0)
    await viewerPage.screenshot({ path: '.artifacts/apps/viewer-light.png' })
    await viewerPage.getByRole('button', { name: /^(收起侧边栏|Collapse sidebar)$/ }).click()
    assert.equal(await viewerPage.getByRole('button', { name: '应用', exact: true }).isVisible(), true)
    await viewerPage.screenshot({ path: '.artifacts/apps/viewer-collapsed.png' })
    await viewerPage.setViewportSize({ width: 390, height: 844 })
    assert.equal(await viewerPage.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
    await viewerPage.screenshot({ path: '.artifacts/apps/viewer-mobile.png' })
    await viewerPage.setViewportSize({ width: 1440, height: 960 })
    // No reload and no local event: another administrator changes this user's role.
    await grant(viewerRole, CAPABILITIES)
    await viewerPage.getByRole('tab', { name: 'AI 分析生成', exact: true }).waitFor({ timeout: 15000 })
    await viewerPage.getByRole('tab', { name: 'AI 分析生成', exact: true }).click()
    await viewerPage.getByRole('textbox', { name: '描述你的分析目标', exact: true }).waitFor()
    await grant(viewerRole, [])
    await viewerPage.getByRole('button', { name: '应用', exact: true }).waitFor({ state: 'detached', timeout: 15000 })
    assert.equal(await viewerPage.locator('.gd-panel').count(), 0, 'revoked pages unmount immediately after authority refresh')
    assert.deepEqual((await ok(viewer, '/gooci/analytics/artifacts')).items, [])
    assert.deepEqual((await ok(viewer, '/gooci/analytics/runs')).items, [])
    await grant(viewerRole, ['artifact:view', 'dataset:execute-bound'])
    await viewerPage.getByRole('button', { name: '应用', exact: true }).waitFor({ timeout: 15000 })
    await command(admin, 'member.add', { tenantId: otherTenant, sourceTenantId: tenantId, username: 'viewer', roles: [otherTenant + ':member'] })
    await viewerPage.evaluate(async tenantId => { const r = await fetch('/auth/tenant', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ tenantId }) }); if (!r.ok) throw Error(await r.text()) }, otherTenant)
    await viewerPage.reload(); await viewerPage.locator('.gooci-logo--hero').waitFor()
    await viewerPage.waitForFunction(async () => (await (await fetch('/gooci/apps')).json()).items.length === 0)
    assert.equal(await viewerPage.getByRole('button', { name: '应用', exact: true }).count(), 0)
    assert.deepEqual(errors, [])
  } catch (error) {
    for (const [i, page] of pages.entries()) await page.screenshot({ path: `.artifacts/apps/failure-${i}.png` }).catch(() => {})
    error.message += '\nBrowser errors: ' + JSON.stringify(errors); throw error
  } finally { await browser?.close(); await app?.close(); await remote.close(); await rm(home, { recursive: true, force: true }) }
})
