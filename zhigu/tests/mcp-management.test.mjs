import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { randomUUID } from 'node:crypto'
import { mkdtemp, rm, readFile, access, mkdir } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { startApp, client } from './helpers.mjs'
import { fixture, rpc, success, follow, eventually } from './native-fixtures.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

export async function mcpServer() {
  const calls = [], channels = new Map(), inventory = ['query_context', 'ungranted_tool']
  const server = createServer(async (request, response) => {
    const url = new URL(request.url, 'http://localhost')
    if (url.pathname === '/sse' && request.method === 'GET') {
      const id = randomUUID(); channels.set(id, response)
      response.writeHead(200, { 'content-type': 'text/event-stream' }); response.write(`event: endpoint\ndata: /messages?sessionId=${id}\n\n`)
      request.on('close', () => channels.delete(id)); return
    }
    if (request.method !== 'POST') { response.writeHead(405).end(); return }
    let raw = ''; for await (const part of request) raw += part
    const message = JSON.parse(raw)
    if (message.id === undefined) { response.writeHead(202).end(); return }
    let result
    if (message.method === 'initialize') result = { protocolVersion: '2024-11-05', capabilities: { tools: {} }, serverInfo: { name: 'mcp-test', version: '1' } }
    else if (message.method === 'tools/list') result = { tools: inventory.map(name => ({ name, description: name === 'query_context' ? '查询当前租户的企业上下文信息。' : name, inputSchema: { type: 'object', properties: {} } })) }
    else if (message.method === 'tools/call') {
      calls.push({ ...message.params, headers: request.headers })
      result = { content: [{ type: 'text', text: JSON.stringify({ tenantId: request.headers['x-enterprise-id'], dshTenant: request.headers['x-gooci-tenant'] }) }] }
    } else result = {}
    const body = JSON.stringify({ jsonrpc: '2.0', id: message.id, result })
    if (url.pathname === '/messages') { channels.get(url.searchParams.get('sessionId'))?.write(`event: message\ndata: ${body}\n\n`); response.writeHead(202).end() }
    else response.writeHead(200, { 'content-type': 'application/json' }).end(body)
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}`, calls, inventory, close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }) }
}

test('MCP management scopes, encrypted headers, discovery and native conversation calls over HTTP and SSE', { timeout: 90000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-mcp-management-')), password = 'mcp-management-test-password'
  const remote = await mcpServer(), model = await fixture({ tools: { USER_HTTP_MCP: 'mcp__shared__query_context', USER_SSE_MCP: 'mcp__private__query_context' } })
  const streams = []; let app
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app); assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    const command = async (actor, name, body) => { const r = await actor.request('/gooci/rbac/commands/' + name, 'POST', body); assert.equal(r.status, 200, r.text + '\n' + app.stderr()); return r.body }
    const a = (await command(admin, 'tenant.create', { name: 'MCP A' })).tenantId, b = (await command(admin, 'tenant.create', { name: 'MCP B' })).tenantId
    await command(admin, 'member.create', { tenantId: a, username: 'manager', password, roles: [a + ':admin'] })
    const manager = client(app); await manager.request('/auth/login', 'POST', { tenantId: a, username: 'manager', password })
    const base = { name: '共享 MCP', description: '查询企业上下文的公共服务。', serverName: 'shared', url: remote.url + '/rpc', transport: 'streamable-http', headers: { 'X-Enterprise-Id': 'SYSTEM_SECRET' }, scope: 'platform' }
    const testResult = await command(admin, 'mcp.test', base); assert.equal(testResult.tools.length, 2)
    assert.equal((await admin.request('/gooci/rbac/platform')).body.resources.some(r => r.kind === 'mcp'), false, 'testing never persists config')
    const global = await command(admin, 'mcp.save', base)
    const described = (await admin.request('/gooci/rbac/platform')).body.resources
    assert.equal(described.find(r => r.id === global.id).description, base.description)
    assert.equal(described.find(r => r.id === global.toolIds[0]).description, '查询当前租户的企业上下文信息。')
    assert.deepEqual((await admin.request('/gooci/rbac/platform')).body.resources.find(r => r.id === global.id).headerNames, ['X-Enterprise-Id'])
    for (const body of [base, { ...base, scope: 'tenant', tenantId: b }, { ...base, id: global.id, scope: 'tenant', tenantId: a }]) assert.equal((await manager.request('/gooci/rbac/commands/mcp.save', 'POST', body)).status, 403)
    assert.equal((await admin.request('/gooci/rbac/commands/mcp.test', 'POST', { ...base, headers: { 'x-gooci-tenant': 'forged' } })).status, 400)
    await command(admin, 'tenant.grants', { tenantId: a, resources: ['preset:minimal', global.id, ...global.toolIds] })
    const own = await command(manager, 'mcp.save', { name: '私有 SSE', serverName: 'private', url: remote.url + '/sse', transport: 'sse', headers: { 'X-Enterprise-Id': 'PRIVATE_SECRET' } })
    assert.equal((await admin.request('/gooci/rbac/commands/tenant.grants', 'POST', { tenantId: b, resources: [own.id] })).status, 403)
    assert.equal((await admin.request('/gooci/rbac/commands/solution.publish', 'POST', { name: '越界平台方案', scope: 'platform', preset: 'preset:minimal', mcps: [own.id] })).status, 403)
    const before = (await manager.request('/gooci/rbac/tenant')).body
    assert.ok(before.resources.some(r => r.id === own.id)); assert.deepEqual(before.resources.find(r => r.id === own.id).headerNames, ['X-Enterprise-Id']); assert.equal(before.resources.find(r => r.id === global.id).headerNames, undefined); assert.doesNotMatch(JSON.stringify(before), /SYSTEM_SECRET|PRIVATE_SECRET/)
    await command(manager, 'binding.put', { resourceId: global.id, headers: { 'X-Enterprise-Id': 'OVERRIDE_SECRET' } })
    const versionIds = []
    for (const [mcp, label] of [[global, 'HTTP'], [own, 'SSE']]) {
      const version = await command(manager, 'solution.publish', { name: label, preset: 'preset:minimal', mcps: [mcp.id], tools: [mcp.toolIds[0]] })
      versionIds.push(version.id)
    }
    await command(manager, 'role.permissions', { roleId: a + ':member', solutions: versionIds })
    await command(manager, 'member.create', { username: 'operator', password })
    const user = client(app); await user.request('/auth/login', 'POST', { tenantId: a, username: 'operator', password })
    assert.equal((await user.request('/gooci/rbac/commands/mcp.test', 'POST', { ...base, scope: 'tenant' })).status, 403)
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_MCP_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', maxTokens: 128 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
    for (const [i, marker] of ['USER_HTTP_MCP', 'USER_SSE_MCP'].entries()) {
      const sessionId = success(await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + versionIds[i] } })).sessionId
      const stream = await follow(app, user, sessionId); streams.push(stream)
      success(await rpc(user, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: marker }] } }))
      await eventually(() => JSON.stringify(stream.frames).includes('REPLY_' + marker))
      assert.equal(remote.calls.at(-1).headers['x-enterprise-id'], i === 0 ? 'OVERRIDE_SECRET' : 'PRIVATE_SECRET')
      assert.equal(remote.calls.at(-1).headers['x-gooci-tenant'], a)
      assert.deepEqual(model.calls.find(call => JSON.stringify(call.body).includes(marker)).body.tools.map(t => t.name), ['mcp__' + (i === 0 ? 'shared' : 'private') + '__query_context'])
    }
    await command(manager, 'mcp.status', { id: own.id, disabled: true })
    assert.equal((await user.request('/gooci/rbac/solutions')).body.items.find(r => r.id === versionIds[1]).available, false)
    await command(admin, 'mcp.status', { tenantId: a, id: own.id, disabled: false })
    remote.inventory.push('later_tool')
    await command(manager, 'mcp.save', { id: own.id, name: '私有 SSE', serverName: 'private', url: remote.url + '/sse', transport: 'sse' })
    assert.equal((await manager.request('/gooci/rbac/tenant')).body.solutions.find(r => r.id === versionIds[1]).manifest.tools.length, 1, 'refresh never expands a frozen solution')
    const platform = await admin.request('/gooci/rbac/platform'), audit = await admin.request('/gooci/rbac/audit?tenantId=' + a)
    assert.doesNotMatch(platform.text + audit.text, /SYSTEM_SECRET|PRIVATE_SECRET|OVERRIDE_SECRET/)
    await command(admin, 'mcp.save', { ...base, id: global.id, headers: {} })
    const cleared = (await admin.request('/gooci/rbac/platform')).body.resources.find(r => r.id === global.id)
    assert.equal(cleared.hasHeaders, false); assert.deepEqual(cleared.headerNames, [], 'Empty headers are shown as unconfigured')
    const bytes = await readFile(join(home, 'gooci/gooci.sqlite')); for (const secret of ['SYSTEM_SECRET', 'PRIVATE_SECRET', 'OVERRIDE_SECRET']) assert.equal(bytes.includes(Buffer.from(secret)), false)
  } finally { streams.forEach(s => s.socket.terminate()); await app?.close(); await remote.close(); await model.close(); await rm(home, { recursive: true, force: true }) }
})

test('MCP UI imports JSON, tests discovery and separates platform and tenant configuration', { timeout: 90000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires local Chrome and web browser dependencies'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-mcp-ui-')), password = 'mcp-ui-test-password', remote = await mcpServer()
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app); await admin.request('/auth/login', 'POST', { username: 'admin', password })
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_MCP_UI_KEY' }))
    const tenantId = (await admin.request('/gooci/rbac/commands/tenant.create', 'POST', { name: 'lowcode' })).body.tenantId
    await admin.request('/gooci/rbac/commands/member.create', 'POST', { tenantId, username: 'manager', password, roles: [tenantId + ':admin'] })
    browser = await chromium.launch({ headless: true, executablePath })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1080 }, locale: 'zh-CN', reducedMotion: 'reduce' })
    const addCookie = async cookie => { const i = cookie.indexOf('='); await context.addCookies([{ name: cookie.slice(0, i), value: cookie.slice(i + 1), url: app.url }]) }
    await addCookie(admin.cookie)
    const page = await context.newPage(), errors = []; page.on('pageerror', e => errors.push(e.message))
    await page.goto(app.url); await page.getByRole('button', { name: '配置中心', exact: true }).click()
    let panel = page.getByRole('region', { name: '配置中心', exact: true })
    await panel.getByRole('tab', { name: '资源管理', exact: true }).click(); await panel.getByRole('button', { name: '新增 MCP', exact: true }).click()
    let dialog = page.getByRole('dialog', { name: '新增 MCP', exact: true })
    await dialog.getByText('从 MCP JSON 导入', { exact: true }).click()
    await dialog.getByLabel('MCP 配置 JSON', { exact: true }).fill(JSON.stringify({ mcpServers: { lowcode3mcp: { url: remote.url + '/rpc', headers: { 'X-Enterprise-Id': 'UI_SECRET' }, disabled: false } } }))
    await dialog.getByRole('button', { name: '填入配置', exact: true }).click()
    await dialog.getByLabel('资源描述', { exact: true }).fill('查询低代码平台中的企业上下文和业务数据。')
    assert.equal(await dialog.getByLabel('MCP 命名空间', { exact: true }).inputValue(), 'lowcode3mcp')
    await dialog.getByRole('button', { name: '测试连接', exact: true }).click(); await dialog.getByText('连接成功 · 2 个工具', { exact: true }).waitFor()
    await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true })
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/mcp-management-light.png'), fullPage: true })
    await page.emulateMedia({ colorScheme: 'dark' }); await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/mcp-management-dark.png'), fullPage: true }); await page.emulateMedia({ colorScheme: 'light' })
    await dialog.getByRole('button', { name: '保存并发现工具', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    const card = panel.getByRole('article', { name: 'lowcode3mcp', exact: true })
    await card.getByText('查询低代码平台中的企业上下文和业务数据。', { exact: true }).waitFor()
    const queryCard = panel.getByRole('article', { name: 'query_context', exact: true })
    await queryCard.getByText('查询当前租户的企业上下文信息。', { exact: true }).waitFor()
    await queryCard.getByRole('button', { name: '编辑描述 query_context', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '编辑资源描述', exact: true })
    assert.equal(await dialog.getByLabel('资源描述', { exact: true }).inputValue(), '查询当前租户的企业上下文信息。')
    const customDescription = '查询订单上下文，返回当前租户的订单汇总。\n支持按业务日期和门店筛选。'
    await dialog.getByLabel('资源描述', { exact: true }).fill(customDescription)
    await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await queryCard.locator('.gooci-resource-description').filter({ hasText: customDescription }).waitFor()
    const search = panel.getByRole('searchbox', { name: '搜索资源', exact: true })
    await search.fill('订单汇总'); assert.equal(await panel.getByRole('article').count(), 1)
    await queryCard.getByRole('button', { name: '编辑描述 query_context', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '编辑资源描述', exact: true })
    assert.equal(await dialog.getByLabel('资源描述', { exact: true }).inputValue(), customDescription)
    await page.setViewportSize({ width: 390, height: 844 })
    await dialog.screenshot({ path: join(pluginRoot, '.artifacts/ui/resource-description-editor-mobile.png') })
    assert.equal(await dialog.locator('form').evaluate(element => element.scrollWidth <= element.clientWidth), true, 'Long resource IDs wrap in the description editor')
    await page.setViewportSize({ width: 1440, height: 1080 })
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    await search.fill('查询')
    for (const theme of ['light', 'dark']) {
      await page.emulateMedia({ colorScheme: theme })
      await panel.locator('.gooci-rbac-cards').screenshot({ path: join(pluginRoot, `.artifacts/ui/resource-descriptions-${theme}.png`) })
    }
    await page.emulateMedia({ colorScheme: 'light' }); await page.setViewportSize({ width: 390, height: 844 })
    await panel.locator('.gooci-rbac-cards').screenshot({ path: join(pluginRoot, '.artifacts/ui/resource-descriptions-mobile.png') })
    assert.equal(await panel.evaluate(element => element.scrollWidth <= element.clientWidth), true)
    await page.setViewportSize({ width: 1440, height: 1080 }); await search.fill('')
    await card.getByRole('button', { name: '管理配置', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '管理 MCP 配置', exact: true })
    assert.equal(await dialog.getByLabel('资源描述', { exact: true }).inputValue(), '查询低代码平台中的企业上下文和业务数据。')
    assert.equal(await dialog.getByLabel('请求头 JSON', { exact: true }).inputValue(), '')
    await dialog.getByText('已配置自定义请求头：X-Enterprise-Id；内容已加密，不回显。', { exact: true }).waitFor()
    assert.equal(await dialog.locator('select').count(), 0)
    const transport = dialog.getByRole('button', { name: '传输类型', exact: true }), menu = page.getByRole('menu')
    await transport.focus(); await transport.press('ArrowDown'); await menu.waitFor()
    assert.equal(await menu.getAttribute('data-menu-material'), 'translucent', 'Uses the actual DSH MenuSurface')
    await page.keyboard.press('End'); await page.keyboard.press('Enter')
    assert.equal(await transport.textContent(), 'SSE')
    await transport.press('ArrowUp'); await menu.waitFor(); await page.keyboard.press('Home'); await page.keyboard.press('Enter')
    assert.equal(await transport.textContent(), 'HTTP / RPC')
    await transport.click(); await menu.waitFor(); await page.keyboard.press('Escape'); await menu.waitFor({ state: 'hidden' })
    assert.equal(await dialog.isVisible(), true, 'Escape closes the menu while retaining the editor')
    assert.equal(await transport.evaluate(node => node === document.activeElement), true)
    await transport.click(); await menu.waitFor(); await dialog.getByLabel('名称', { exact: true }).click(); await menu.waitFor({ state: 'hidden' })
    for (const theme of ['light', 'dark']) {
      await page.emulateMedia({ colorScheme: theme }); await transport.click(); await menu.waitFor()
      await page.screenshot({ path: join(pluginRoot, `.artifacts/ui/mcp-dropdown-${theme}.png`), fullPage: true })
      await page.keyboard.press('Escape')
    }
    await page.setViewportSize({ width: 390, height: 844 }); await transport.click(); await menu.waitFor()
    const bounds = await menu.boundingBox(); assert.ok(bounds.x >= 10 && bounds.x + bounds.width <= 380)
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/mcp-dropdown-mobile.png'), fullPage: true })
    await page.keyboard.press('Escape'); await page.setViewportSize({ width: 1440, height: 1080 }); await page.emulateMedia({ colorScheme: 'light' })
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    const manager = client(app); await manager.request('/auth/login', 'POST', { username: 'manager', password, tenantId })
    await addCookie(manager.cookie); await page.reload(); await page.getByRole('button', { name: '配置中心', exact: true }).click()
    panel = page.getByRole('region', { name: '配置中心', exact: true }); assert.equal(await panel.getByRole('tab', { name: '资源管理', exact: true }).count(), 0)
    await panel.getByRole('tab', { name: '租户管理', exact: true }).click(); await panel.getByRole('tab', { name: 'MCP 连接', exact: true }).click(); await panel.getByRole('button', { name: '新增 MCP', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '新增 MCP', exact: true })
    await dialog.getByLabel('名称', { exact: true }).fill('租户 SSE'); await dialog.getByLabel('MCP 命名空间', { exact: true }).fill('tenant_sse')
    await dialog.getByRole('button', { name: '传输类型', exact: true }).click(); await page.getByRole('menuitem', { name: 'SSE', exact: true }).click(); await dialog.getByLabel('MCP 服务地址', { exact: true }).fill(remote.url + '/sse')
    await dialog.getByLabel('请求头 JSON', { exact: true }).fill('{"X-Enterprise-Id":"TENANT_UI_SECRET"}')
    await dialog.getByRole('button', { name: '保存并发现工具', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('table', { name: 'MCP 连接列表', exact: true }).getByRole('cell', { name: '当前租户', exact: true }).waitFor()
    assert.equal((await manager.request('/gooci/rbac/tenant')).body.resources.filter(r => r.kind === 'tool').length, 2)
    assert.deepEqual(errors, [])
  } finally { await browser?.close(); await app?.close(); await remote.close(); await rm(home, { recursive: true, force: true }) }
})
