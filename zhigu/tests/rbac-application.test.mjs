import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, readFile, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { createServer } from 'node:http'
import { startApp, client } from './helpers.mjs'
import { eventually, fixture, follow, rpc, success } from './native-fixtures.mjs'

async function mcpFixture() {
  const calls = [], tools = ['query_orders', 'delete_orders']
  const server = createServer(async (request, response) => {
    if (request.method !== 'POST') { response.writeHead(405); response.end(); return }
    let raw = ''; for await (const part of request) raw += part
    const body = JSON.parse(raw)
    if (body.id === undefined) { response.writeHead(202); response.end(); return }
    let result
    if (body.method === 'initialize') result = { protocolVersion: '2025-03-26', capabilities: { tools: { listChanged: true } }, serverInfo: { name: 'fixture', version: '1' } }
    else if (body.method === 'tools/list') result = { tools: tools.map(name => ({ name, description: name, inputSchema: { type: 'object', properties: {} } })) }
    else if (body.method === 'tools/call') { calls.push({ ...body.params, tenant: request.headers['x-gooci-tenant'], credential: request.headers.authorization }); result = { content: [{ type: 'text', text: 'ORDERS_' + request.headers['x-gooci-tenant'] }] } }
    else result = {}
    response.writeHead(200, { 'content-type': 'application/json' }); response.end(JSON.stringify({ jsonrpc: '2.0', id: body.id, result }))
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}/mcp`, calls, tools, close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }) }
}

test('real DSH: tenant delivery, MCP allowlist, live revocation, tenant switching and restart', { timeout: 120000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-rbac-app-'))
  const password = 'rbac-app-fixture-password'
  const model = await fixture({ tools: { USER_MCP_ALLOW: 'mcp__erp__query_orders', USER_MCP_DENY: 'mcp__erp__delete_orders', USER_MCP_ROTATE: 'mcp__erp__query_orders' } })
  const mcp = await mcpFixture(); const streams = []
  let app
  try {
    const business = join(home, 'business.patch.yml')
    await writeFile(business, `- insert:\n    - id: preset-business-orders\n      name: '@deepseek-ai/dsh-agent-preset'\n      config:\n        id: business-orders\n        plugins:\n          - id: persona\n            name: '@deepseek-ai/dsh-persona'\n            config:\n              prefix: You are an order analysis assistant.\n              complete: true\n              includeRuntimeContext: false\n`)
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password }, ['--patch', business])
    let admin = client(app)
    success((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status === 200 ? { ok: true } : { ok: false })
    const command = async (actor, name, body) => {
      const response = await actor.request('/gooci/rbac/commands/' + name, 'POST', body)
      assert.equal(response.status, 200, response.text + '\n' + actor.diagnostics()); return response.body
    }
    const a = (await command(admin, 'tenant.create', { name: '甲公司' })).tenantId
    const b = (await command(admin, 'tenant.create', { name: '乙公司' })).tenantId
    const managerId = (await command(admin, 'member.create', { tenantId: a, username: 'manager', password, roles: [a + ':admin'] })).userId
    const manager = client(app)
    assert.equal((await manager.request('/auth/login', 'POST', { username: 'manager', password, tenantId: a })).body.user.tenantAdmin, true)
    assert.equal((await manager.request('/gooci/rbac/platform')).status, 403)
    assert.equal((await manager.request('/gooci/rbac/tenant?tenantId=' + b)).status, 403)
    assert.equal((await manager.request('/gooci/rbac/commands/tenant.grants', 'POST', { tenantId: a, resources: [] })).status, 403)
    const ungranted = await manager.request('/gooci/rbac/commands/solution.publish', 'POST', { name: '越权', preset: 'preset:minimal', tools: ['tool:bash'] })
    assert.equal(ungranted.status, 403, ungranted.text + '\n' + manager.diagnostics())
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_RBAC_MODEL_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', maxTokens: 128 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    await command(admin, 'resource.put', { id: 'mcp:erp', kind: 'mcp', name: '订单系统', config: { serverName: 'erp', url: mcp.url, credentialRequired: true } })
    await command(admin, 'resource.put', { id: 'tool:erp-query', kind: 'tool', name: '查询订单', config: { toolName: 'mcp__erp__query_orders', mcpId: 'mcp:erp', rawName: 'query_orders' } })
    await command(admin, 'resource.put', { id: 'preset:orders', kind: 'preset', name: '订单业务预设', config: { presetId: 'business-orders' } })
    const resources = ['preset:orders', 'mcp:erp', 'tool:erp-query']
    await command(admin, 'tenant.grants', { tenantId: a, resources })
    await command(admin, 'tenant.grants', { tenantId: b, resources })
    const version = await command(manager, 'solution.publish', { name: '订单查询', preset: 'preset:orders', tools: ['tool:erp-query'], mcps: ['mcp:erp'], instructions: '只查询本租户订单。' })
    const role = (await command(manager, 'role.create', { name: '订单专员' })).id
    await command(manager, 'role.permissions', { roleId: role, solutions: [version.id] })
    const userId = (await command(manager, 'member.create', { username: 'operator', password, roles: [role] })).userId
    let user = client(app)
    assert.equal((await user.request('/auth/login', 'POST', { username: 'operator', password, tenantId: a })).status, 200)
    assert.equal((await user.request('/gooci/rbac/tenant')).status, 403)
    assert.equal((await user.request('/gooci/rbac/commands/role.create', 'POST', { name: '越权' })).status, 403)
    assert.equal((await user.request('/gooci/rbac/solutions')).body.items[0].available, false, 'delivery waits for required tenant credentials')
    await command(manager, 'binding.put', { resourceId: 'mcp:erp', credential: 'TENANT_A_SECRET' })
    const solutions = await user.request('/gooci/rbac/solutions')
    assert.deepEqual(solutions.body.items.map(row => row.id), [version.id])
    assert.doesNotMatch(solutions.text, /TENANT_A_SECRET|manifest|definition/)
    const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
    assert.ok(workspace.path.includes(a) && workspace.path.includes(userId))
    const denied = await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'standard' } })
    assert.equal(denied.ok, false)
    const selected = 'gooci:' + version.id
    const roster = success(await rpc(user, 'agentPresets/list'))
    assert.deepEqual(roster.presets.map(row => row.id), [selected])
    assert.equal((await rpc(user, 'agentPresets/read', { agentPreset: selected })).ok, false)
    const sessionId = success(await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: selected } })).sessionId
    await writeFile(join(workspace.path, 'private.txt'), 'TENANT_A_FILE')
    const stream = await follow(app, user, sessionId); streams.push(stream)
    const prompt = async label => {
      success(await rpc(user, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: label }] } }))
      await eventually(() => JSON.stringify(stream.frames).includes('REPLY_' + label))
    }
    await prompt('USER_MCP_ALLOW')
    assert.equal(mcp.calls.length, 1); assert.equal(mcp.calls[0].tenant, a); assert.equal(mcp.calls[0].credential, 'Bearer TENANT_A_SECRET')
    const first = model.calls.find(call => JSON.stringify(call.body).includes('USER_MCP_ALLOW'))
    assert.deepEqual(first.body.tools.map(row => row.name), ['mcp__erp__query_orders'])
    await prompt('USER_MCP_DENY')
    assert.equal(mcp.calls.length, 1, 'ungranted tool is never dispatched even when the model names it')
    await command(manager, 'binding.put', { resourceId: 'mcp:erp', credential: 'TENANT_A_ROTATED' })
    mcp.tools.push('export_orders')
    await prompt('USER_MCP_ROTATE')
    assert.equal(mcp.calls.at(-1).credential, 'Bearer TENANT_A_ROTATED')
    assert.deepEqual(model.calls.find(call => JSON.stringify(call.body).includes('USER_MCP_ROTATE')).body.tools.map(row => row.name), ['mcp__erp__query_orders'], 'new MCP tools do not expand a published grant')
    await command(manager, 'role.permissions', { roleId: role, solutions: [] })
    assert.equal((await rpc(user, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_REVOKED' }] } })).ok, false)
    assert.equal((await user.request('/gooci/rbac/solutions')).body.items.length, 0)
    await command(manager, 'role.permissions', { roleId: role, solutions: [version.id] })
    await command(admin, 'member.add', { tenantId: b, sourceTenantId: a, username: 'operator' })
    assert.equal((await user.request('/auth/tenant', 'POST', { tenantId: randomUUID() })).status, 403)
    const oldCookie = user.cookie
    assert.equal((await user.request('/auth/tenant', 'POST', { tenantId: b })).status, 200)
    assert.equal((await client(app, oldCookie).request('/auth/me')).status, 401)
    const workspaceB = success(await rpc(user, 'workspace/initializeDefault')).workspace
    assert.notEqual(workspaceB.path, workspace.path)
    assert.equal((await user.request('/api/file?path=' + encodeURIComponent(join(workspace.path, 'private.txt')))).status, 404)
    assert.equal((await rpc(user, 'session/page', { request: { sessionId } })).ok, false)
    await user.request('/auth/tenant', 'POST', { tenantId: a })
    const cookie = user.cookie, adminCookie = admin.cookie
    streams.forEach(item => item.socket.terminate())
    await app.close(); app = await startApp(home); user = client(app, cookie); admin = client(app, adminCookie)
    assert.equal((await user.request('/auth/me')).body.user.userId, userId)
    assert.equal(success(await rpc(user, 'workspace/initializeDefault')).workspace.workspaceId, workspace.workspaceId)
    assert.ok(success(await rpc(user, 'session/list', { _request: {} })).items.some(row => JSON.stringify(row).includes(sessionId)))
    success(await rpc(user, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_AFTER_RESTART' }] } }))
    await eventually(() => model.calls.some(call => JSON.stringify(call.body).includes('USER_AFTER_RESTART')))
    assert.match(JSON.stringify(model.calls.at(-1).body), /order analysis assistant/, 'published custom preset survives removal of its deployment overlay')
    assert.equal(await readFile(join(workspace.path, 'private.txt'), 'utf8'), 'TENANT_A_FILE')
    const audit = await admin.request('/gooci/rbac/audit?tenantId=' + a)
    assert.ok(audit.body.some(row => row.action === 'tool.executed'))
    assert.doesNotMatch(audit.text, /TENANT_A_SECRET|TENANT_A_ROTATED|FAKE_RBAC/)
    const dbBytes = await readFile(join(home, 'gooci/gooci.sqlite'))
    assert.equal(dbBytes.includes(Buffer.from('TENANT_A_SECRET')), false)
    assert.equal(dbBytes.includes(Buffer.from('TENANT_A_ROTATED')), false)
    assert.equal((await admin.request('/gooci/rbac/commands/member.update', 'POST', { tenantId: a, userId: managerId, disabled: true })).status, 403)
  } finally { streams.forEach(item => item.socket.terminate()); await app?.close(); await model.close(); await mcp.close(); await rm(home, { recursive: true, force: true }) }
})
