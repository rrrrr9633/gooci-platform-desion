import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createPublicKey, verify, randomUUID } from 'node:crypto'
import { setup, command } from './integration-fixtures.mjs'
import { fixture, rpc, success, eventually } from './native-fixtures.mjs'

test('native MCP calls carry signed per-user identity, target audience and current application authority', { timeout: 90000 }, async () => {
  const calls = [], model = await fixture({ tools: { USER_IDENTITY_A: 'mcp__identity__whoami', USER_IDENTITY_B: 'mcp__identity__whoami' } })
  let f
  const remote = createServer(async (req, res) => {
    if (req.method !== 'POST') { res.writeHead(405); res.end(); return }
    let raw = ''; for await (const part of req) raw += part
    const body = JSON.parse(raw)
    if (body.id === undefined) { res.writeHead(202); res.end(); return }
    let result = {}
    if (body.method === 'initialize') result = { protocolVersion: '2025-03-26', capabilities: { tools: {} }, serverInfo: { name: 'identity', version: '1' } }
    if (body.method === 'tools/list') result = { tools: [{ name: 'whoami', description: 'Return authenticated business user', inputSchema: { type: 'object', properties: {} } }] }
    if (body.method === 'tools/call') {
      const token = req.headers.authorization?.slice(7), parts = token?.split('.')
      assert.equal(parts?.length, 3)
      const jwks = (await f.guest.request('/.well-known/gooci-jwks.json')).body.keys
      assert.equal(verify('RSA-SHA256', Buffer.from(parts.slice(0, 2).join('.')), createPublicKey({ key: jwks[0], format: 'jwk' }), Buffer.from(parts[2], 'base64url')), true)
      const claims = JSON.parse(Buffer.from(parts[1], 'base64url'))
      assert.equal(claims.aud, url); assert.equal(claims.iss, f.app.url); assert.equal(claims.tenant_id, 'ai-demo1')
      assert.equal(claims.dsh_tenant_id, f.tenantId); assert.equal(claims.client_id, f.integration.clientId)
      assert.ok(claims.exp - claims.iat <= 60)
      calls.push(claims); result = { content: [{ type: 'text', text: 'Verified user ' + claims.sub }] }
    }
    res.writeHead(200, { 'content-type': 'application/json' }); res.end(JSON.stringify({ jsonrpc: '2.0', id: body.id, result }))
  })
  await new Promise(resolve => remote.listen(0, '127.0.0.1', resolve))
  const url = `http://127.0.0.1:${remote.address().port}/mcp`
  try {
    f = await setup()
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_IDENTITY' }))
    success(await rpc(f.admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', maxTokens: 128 }] } }))
    success(await rpc(f.admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const mcp = await command(f.admin, 'mcp.save', { tenantId: f.tenantId, name: '用户身份', serverName: 'identity', url, transport: 'streamable-http', userIdentity: true })
    const solution = await command(f.admin, 'solution.publish', { tenantId: f.tenantId, name: '身份对话', preset: 'preset:standard', tools: mcp.toolIds, mcps: [mcp.id] })
    await command(f.admin, 'tenant.solutions', { tenantId: f.tenantId, solutions: [solution.id], includeDependencies: true })
    await command(f.admin, 'role.permissions', { tenantId: f.tenantId, roleId: f.tenantId + ':member', solutions: [solution.id] })
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, clientId: f.integration.clientId, solutions: [solution.id] })).status, 200)
    const users = await Promise.all(['a', 'b'].map(async id => {
      const session = await f.exchange(await f.ticket({ subject: 'business-' + id, login_name: 'employee-' + id, display_name: id }))
      const user = f.bearer(session.body.access_token)
      const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
      const sessionId = success(await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + solution.id } })).sessionId
      return { user, sessionId, id }
    }))
    await Promise.all(users.map(({ user, sessionId, id }) => rpc(user, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_IDENTITY_' + id.toUpperCase() }] } }).then(success)))
    await eventually(() => calls.length === 2)
    for (const call of model.calls) assert.ok((call.body.tools ?? []).every(tool => tool.name.startsWith('mcp__') || tool.name === 'ask_user_question'), 'Embedded models only receive MCP and interaction tools')
    assert.deepEqual(calls.map(c => c.sub).sort(), ['business-a', 'business-b'])
    assert.notEqual(calls[0].dsh_user_id, calls[1].dsh_user_id)
    await f.guest.request('/openapi/v1/sessions/revoke', 'POST', { subject: 'business-a' }, { headers: f.serviceHeaders })
    assert.equal((await users[0].user.request('/auth/me')).status, 401)
    assert.equal((await users[1].user.request('/auth/me')).status, 200)
  } finally { await f?.close(); await model.close(); await new Promise(resolve => { remote.close(resolve); remote.closeAllConnections() }) }
})
