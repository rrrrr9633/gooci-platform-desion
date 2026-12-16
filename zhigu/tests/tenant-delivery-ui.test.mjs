import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('native tenant delivery finds existing scoped plans, groups resource grants and delivers dependencies before roles and members', { timeout: 90000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires local Chrome and DSH web browser dependencies'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-delivery-ui-')), password = 'delivery-ui-fixture-password'
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app)
    const systemTenantId = (await admin.request('/auth/login', 'POST', { username: 'admin', password })).body.user.tenantId
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_DELIVERY_UI_KEY' }))
    const command = async (name, body) => {
      const response = await admin.request('/gooci/rbac/commands/' + name, 'POST', body)
      assert.equal(response.status, 200, response.text); return response.body
    }
    const first = await command('solution.publish', { tenantId: systemTenantId, name: '只能对话', preset: 'preset:minimal', tools: [] })
    const source = await command('solution.publish', { tenantId: systemTenantId, solutionId: first.solutionId, name: '只能对话', preset: 'preset:minimal', tools: [] })
    await command('resource.put', { id: 'mcp:demo', kind: 'mcp', name: '演示连接', config: { serverName: 'demo', url: 'http://127.0.0.1:1/mcp' } })
    browser = await chromium.launch({ headless: true, executablePath })
    const context = await browser.newContext({ locale: 'zh-CN', colorScheme: 'light', reducedMotion: 'reduce', viewport: { width: 1440, height: 1000 } })
    const split = admin.cookie.indexOf('='); await context.addCookies([{ name: admin.cookie.slice(0, split), value: admin.cookie.slice(split + 1), url: app.url }])
    const page = await context.newPage(), errors = []
    page.on('pageerror', error => errors.push(error.message))
    await page.goto(app.url)
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    const panel = page.getByRole('region', { name: '配置中心', exact: true })
    await panel.getByRole('tab', { name: '租户管理', exact: true }).click()
    await panel.getByRole('button', { name: '创建租户', exact: true }).click()
    let dialog = page.getByRole('dialog', { name: '创建租户', exact: true })
    await dialog.getByLabel('名称', { exact: true }).fill('lowcode')
    await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('table', { name: '租户方案列表', exact: true }).waitFor()
    assert.deepEqual(await panel.getByRole('tablist', { name: '租户管理明细', exact: true }).getByRole('tab').allTextContents(), ['租户方案', '业务角色', '租户成员', 'MCP 连接', '第三方接入', '审计记录'])
    assert.equal(await panel.getByRole('tab', { name: '租户方案', exact: true }).getAttribute('aria-selected'), 'true')
    const tenantId = (await admin.request('/gooci/rbac/platform')).body.tenants.find(item => item.name === 'lowcode').tenantId
    await panel.getByRole('button', { name: '授予资源', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '租户资源授权', exact: true })
    await dialog.getByRole('button', { name: '按业务方案选择资源', exact: true }).click()
    await page.getByRole('menuitem', { name: '只能对话 · v2（系统管理）', exact: true }).click()
    await dialog.getByRole('button', { name: '勾选依赖资源', exact: true }).click()
    assert.equal(await dialog.getByRole('checkbox', { name: '预设 · 精简助手', exact: true }).isChecked(), true)
    assert.equal(await dialog.getByRole('checkbox', { name: '工具 · bash', exact: true }).isChecked(), false)
    await dialog.getByRole('button', { name: '全选', exact: true }).click()
    assert.equal(await dialog.getByRole('checkbox', { name: 'MCP · 演示连接', exact: true }).isChecked(), true)
    await dialog.getByRole('button', { name: '取消全选', exact: true }).click()
    await dialog.getByRole('button', { name: '工具', exact: true }).click()
    await dialog.getByRole('button', { name: '全选当前结果', exact: true }).click()
    await dialog.getByRole('searchbox', { name: '搜索授权资源', exact: true }).fill('bash')
    await dialog.getByRole('button', { name: '取消当前结果', exact: true }).click()
    await dialog.getByRole('searchbox', { name: '搜索授权资源', exact: true }).fill('')
    assert.equal(await dialog.getByRole('checkbox', { name: '工具 · read', exact: true }).isChecked(), true, 'Filtering preserves hidden selections')
    await dialog.getByRole('button', { name: '全部', exact: true }).click()
    assert.equal(await dialog.getByRole('checkbox', { name: '预设 · 精简助手', exact: true }).isChecked(), false)
    await dialog.getByRole('button', { name: '取消全选工具', exact: true }).click()
    await dialog.getByRole('button', { name: '全选预设', exact: true }).click()
    assert.equal(await dialog.getByRole('checkbox', { name: '预设 · 通用助手', exact: true }).isChecked(), true)
    await dialog.getByRole('button', { name: '取消全选预设', exact: true }).click()
    await dialog.getByRole('button', { name: '勾选依赖资源', exact: true }).click()
    await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true })
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/tenant-resource-grants-light.png'), fullPage: true })
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/tenant-resource-grants-dark.png'), fullPage: true })
    await page.emulateMedia({ colorScheme: 'light' })
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    assert.equal((await admin.request('/gooci/rbac/tenant?tenantId=' + tenantId)).body.resources.length, 0)
    await panel.getByRole('button', { name: '授予方案', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '租户方案授权', exact: true })
    await dialog.getByRole('checkbox', { name: '只能对话 · v2', exact: true }).check()
    await dialog.getByText('来自其他租户的方案将以副本交付，原方案保持不变。MCP 凭证需在本租户的「MCP 连接」中单独配置。', { exact: true }).waitFor()
    await dialog.getByRole('checkbox', { name: '同时授予所需资源', exact: true }).uncheck()
    assert.equal(await dialog.getByRole('button', { name: '保存', exact: true }).isEnabled(), false)
    await dialog.getByText(/还缺少 1 项资源授权/).waitFor()
    await dialog.getByRole('checkbox', { name: '同时授予所需资源', exact: true }).check()
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/tenant-solution-delivery-light.png'), fullPage: true })
    await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('table', { name: '租户方案列表' }).getByText('只能对话', { exact: true }).waitFor()
    const delivery = (await admin.request('/gooci/rbac/tenant?tenantId=' + tenantId)).body
    assert.deepEqual(delivery.resources.map(item => item.id), ['preset:minimal'])
    assert.notEqual(delivery.solutions[0].id, source.id)
    assert.equal(delivery.solutions[0].tenantId, tenantId)
    assert.equal((await admin.request('/gooci/rbac/platform')).body.solutions.find(item => item.id === source.id).tenantId, systemTenantId)
    await panel.getByRole('tab', { name: '业务角色', exact: true }).click()
    const role = panel.getByRole('table', { name: '业务角色列表' }).getByRole('row').filter({ has: page.getByText('普通成员', { exact: true }) })
    await role.getByRole('button', { name: '方案授权', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '角色方案授权', exact: true })
    await dialog.getByRole('checkbox', { name: '只能对话 · v1', exact: true }).check()
    await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('tab', { name: '租户成员', exact: true }).click()
    for (const username of ['admin', 'lowcode001']) {
      await panel.getByRole('button', { name: '创建成员', exact: true }).click()
      dialog = page.getByRole('dialog', { name: '创建租户成员', exact: true })
      await dialog.getByLabel('账号', { exact: true }).fill(username)
      await dialog.getByLabel('初始密码', { exact: true }).fill(password)
      if (username === 'admin') await dialog.getByRole('checkbox', { name: '租户管理员', exact: true }).check()
      await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
      await panel.getByRole('table', { name: '租户成员列表' }).getByText(username, { exact: true }).waitFor()
    }
    const member = client(app), manager = client(app)
    assert.equal((await member.request('/auth/login', 'POST', { username: 'lowcode001', password, tenantId })).status, 200)
    assert.equal((await manager.request('/auth/login', 'POST', { username: 'admin', password, tenantId })).body.user.tenantAdmin, true)
    assert.deepEqual(success(await rpc(member, 'agentPresets/list')).presets.map(item => item.name), ['只能对话 · v1'])
    assert.equal(errors.length, 0, errors.join('\n'))
  } finally { await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true }) }
})
