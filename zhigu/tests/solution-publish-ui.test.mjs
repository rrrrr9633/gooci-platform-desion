import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('solution publishing preserves selections across searchable tool and MCP tabs in platform and tenant scopes', { timeout: 90000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires local Chrome and DSH web browser dependencies'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-solution-ui-')), password = 'solution-ui-fixture-password'
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app)
    await admin.request('/auth/login', 'POST', { username: 'admin', password })
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_SOLUTION_UI_KEY' }))
    const command = async (name, body) => {
      const response = await admin.request('/gooci/rbac/commands/' + name, 'POST', body)
      assert.equal(response.status, 200, response.text); return response.body
    }
    for (const [key, name] of [['orders', '订单服务'], ['inventory', '库存服务'], ['disabled', '停用服务']]) {
      await command('resource.put', { id: 'mcp:picker-' + key, kind: 'mcp', name, config: { serverName: key, url: 'http://127.0.0.1:1/mcp' } })
    }
    await command('resource.put', { id: 'tool:picker-disabled', kind: 'tool', name: '停用工具', config: { toolName: 'picker_disabled' } })
    await command('resource.status', { id: 'tool:picker-disabled', disabled: true })
    await command('resource.status', { id: 'mcp:picker-disabled', disabled: true })
    const tenantId = (await command('tenant.create', { name: '页签测试租户' })).tenantId
    const grants = ['preset:minimal', 'tool:bash', 'tool:read', 'mcp:picker-orders', 'mcp:picker-inventory']
    await command('tenant.grants', { tenantId, resources: grants })
    const catalog = (await admin.request('/gooci/rbac/platform')).body
    browser = await chromium.launch({ headless: true, executablePath })
    const context = await browser.newContext({ locale: 'zh-CN', colorScheme: 'light', reducedMotion: 'reduce', viewport: { width: 1440, height: 1000 } })
    const split = admin.cookie.indexOf('='); await context.addCookies([{ name: admin.cookie.slice(0, split), value: admin.cookie.slice(split + 1), url: app.url }])
    const page = await context.newPage(), errors = []
    page.on('pageerror', error => errors.push(error.message))
    await page.goto(app.url)
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    const panel = page.getByRole('region', { name: '配置中心', exact: true })
    const dialog = page.getByRole('dialog', { name: '发布方案版本', exact: true })
    const toolsTab = dialog.getByRole('tab', { name: /^工具/ }), mcpsTab = dialog.getByRole('tab', { name: /^MCP/ })
    const toolSearch = dialog.getByRole('searchbox', { name: '搜索方案工具', exact: true })
    const mcpSearch = dialog.getByRole('searchbox', { name: '搜索方案MCP', exact: true })
    await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true })
    for (const scope of ['platform', 'tenant']) {
      if (scope === 'tenant') {
        await panel.getByRole('tab', { name: '租户管理', exact: true }).click()
        await panel.getByRole('button', { name: '管理 页签测试租户', exact: true }).click()
      }
      await panel.getByRole('button', { name: scope === 'platform' ? '发布平台方案' : '发布租户方案', exact: true }).click()
      await dialog.getByLabel('名称', { exact: true }).fill('页签方案-' + scope)
      assert.equal(await dialog.getByRole('tabpanel').count(), 1)
      assert.equal(await toolsTab.getAttribute('aria-selected'), 'true')
      assert.equal(await toolsTab.textContent(), '工具（0）')
      await dialog.getByRole('button', { name: '全选', exact: true }).click()
      const resources = catalog.resources.filter(item => scope === 'platform' || grants.includes(item.id))
      assert.equal(await dialog.getByRole('checkbox', { checked: true }).count(), resources.filter(item => item.kind === 'tool' && !item.disabled).length)
      if (scope === 'platform') assert.equal(await dialog.getByRole('checkbox', { name: '停用工具', exact: true }).isDisabled(), true)
      await page.screenshot({ path: join(pluginRoot, `.artifacts/ui/solution-${scope}-tools.png`), fullPage: true })
      await dialog.getByRole('button', { name: '取消全选', exact: true }).click()
      assert.equal(await dialog.getByRole('checkbox', { checked: true }).count(), 0)
      await toolSearch.fill('执行 Bash 命令')
      assert.equal(await dialog.getByRole('checkbox', { name: 'bash', exact: true }).count(), 1, 'Tool descriptions are searchable')
      await dialog.getByText('执行 Bash 命令，处理文件、运行程序和完成终端任务。', { exact: true }).waitFor()
      await toolSearch.fill('BASH')
      await dialog.getByRole('button', { name: '全选当前结果', exact: true }).click()
      await toolSearch.fill('tool:read')
      await dialog.getByRole('button', { name: '全选当前结果', exact: true }).click()
      await dialog.getByRole('button', { name: '取消当前结果', exact: true }).click()
      assert.equal(await toolsTab.textContent(), '工具（1）', 'Filtered deselection preserves hidden bash')
      await dialog.getByRole('button', { name: '全选当前结果', exact: true }).click()
      await toolSearch.fill('no-such-tool')
      assert.equal(await dialog.getByText('没有匹配的工具', { exact: true }).count(), 1)
      assert.equal(await dialog.getByRole('button', { name: '全选当前结果', exact: true }).isDisabled(), true)
      await toolsTab.focus(); await toolsTab.press('ArrowRight')
      assert.equal(await mcpsTab.getAttribute('aria-selected'), 'true')
      assert.equal(await mcpSearch.inputValue(), '')
      await dialog.getByRole('button', { name: '全选', exact: true }).click()
      assert.equal(await dialog.getByRole('checkbox', { checked: true }).count(), 2)
      if (scope === 'platform') assert.equal(await dialog.getByRole('checkbox', { name: '停用服务', exact: true }).isChecked(), false)
      await dialog.getByRole('button', { name: '取消全选', exact: true }).click()
      await mcpSearch.fill('mcp:picker-orders')
      await dialog.getByRole('button', { name: '全选当前结果', exact: true }).click()
      await mcpSearch.fill('no-such-mcp')
      await mcpsTab.press('Home')
      assert.equal(await toolSearch.inputValue(), 'no-such-tool', 'Each tab preserves its own query')
      await toolSearch.fill('')
      assert.equal(await dialog.getByRole('checkbox', { name: 'bash', exact: true }).isChecked(), true)
      assert.equal(await dialog.getByRole('checkbox', { name: 'read', exact: true }).isChecked(), true)
      await toolsTab.press('End')
      assert.equal(await mcpSearch.inputValue(), 'no-such-mcp')
      await mcpSearch.fill('')
      await page.screenshot({ path: join(pluginRoot, `.artifacts/ui/solution-${scope}-mcps.png`), fullPage: true })
      if (scope === 'platform') {
        await page.emulateMedia({ colorScheme: 'dark' })
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/solution-platform-dark.png'), fullPage: true })
        await page.emulateMedia({ colorScheme: 'light' })
        await page.setViewportSize({ width: 390, height: 844 })
        const bounds = await dialog.boundingBox()
        assert.ok(bounds.x >= 0 && bounds.x + bounds.width <= 390)
        assert.equal(await dialog.evaluate(element => element.scrollWidth <= element.clientWidth), true)
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/solution-platform-mobile.png'), fullPage: true })
        await page.setViewportSize({ width: 1440, height: 1000 })
      }
      await mcpSearch.fill('no-such-mcp')
      await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
      const published = (await admin.request('/gooci/rbac/platform')).body.solutions.find(item => item.name === '页签方案-' + scope)
      assert.deepEqual(published.manifest.tools.sort(), ['tool:bash', ...resources.filter(item => item.id.startsWith('tool:read')).map(item => item.id)].sort())
      assert.deepEqual(published.manifest.mcps, ['mcp:picker-orders'])
      assert.equal(published.tenantId ?? null, scope === 'platform' ? null : tenantId)
      if (scope === 'tenant') {
        const row = panel.getByRole('table', { name: '租户方案列表' }).getByRole('row').filter({ has: page.getByText('页签方案-tenant', { exact: true }) })
        await row.getByRole('button', { name: '发布新版本', exact: true }).click()
        assert.equal(await toolSearch.inputValue(), '')
        assert.equal(await dialog.getByRole('checkbox', { checked: true }).count(), 2)
        await dialog.getByRole('button', { name: '取消全选', exact: true }).click()
        await mcpsTab.click()
        assert.equal(await dialog.getByRole('checkbox', { checked: true }).count(), 1)
        await dialog.getByRole('button', { name: '取消全选', exact: true }).click()
        await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
        const versions = (await admin.request('/gooci/rbac/platform')).body.solutions.filter(item => item.solutionId === published.solutionId)
        assert.deepEqual(versions.find(item => item.version === 2).manifest.tools, [])
        assert.deepEqual(versions.find(item => item.version === 2).manifest.mcps, [])
        assert.deepEqual(versions.find(item => item.version === 1).manifest.tools.sort(), ['tool:bash', 'tool:read'])
        await panel.getByRole('button', { name: '发布租户方案', exact: true }).click()
        assert.equal(await toolsTab.textContent(), '工具（0）', 'A new dialog resets the previous selections')
        await dialog.getByRole('button', { name: '取消', exact: true }).click()
      }
    }
    assert.deepEqual(errors, [])
  } finally {
    await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true })
  }
})
