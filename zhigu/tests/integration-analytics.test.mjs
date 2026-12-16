import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createPublicKey, verify } from 'node:crypto'
import { setup, command } from './integration-fixtures.mjs'
import { dataMcp, dashboardSpec } from './analytics-fixtures.mjs'
import { CAPABILITIES } from '../libs/gooci-dsh-analytics-core/index.mjs'

test('dashboard gateway signs each embedded user and never falls back to setup credentials', { timeout: 90000 }, async () => {
  const remote = await dataMcp({ lowcode: true }), calls = [], failures = []
  let f, key, setupComplete = false, systemFallback = false
  const proxy = createServer(async (request, response) => {
    if (request.method !== 'POST') { response.writeHead(405).end(); return }
    try {
      let raw = ''; for await (const part of request) raw += part
      const message = JSON.parse(raw), auth = request.headers.authorization
      let claims
      if (auth) {
        const parts = auth.slice(7).split('.')
        assert.equal(parts.length, 3)
        assert.equal(verify('RSA-SHA256', Buffer.from(parts.slice(0, 2).join('.')), key, Buffer.from(parts[2], 'base64url')), true)
        claims = JSON.parse(Buffer.from(parts[1], 'base64url'))
        assert.equal(claims.aud, url); assert.equal(claims.iss, f.app.url)
        assert.equal(claims.client_id, f.integration.clientId); assert.equal(claims.tenant_id, 'ai-demo1')
        assert.equal(claims.dsh_tenant_id, f.tenantId); assert.equal(claims.scope, 'mcp:invoke')
        assert.ok(claims.exp > Date.now() / 1000 && claims.exp - claims.iat <= 60)
      } else {
        assert.equal(setupComplete, false, 'business calls must not reuse administrator setup credentials')
        assert.equal(request.headers['x-setup-key'], 'fixture-setup')
      }
      calls.push({ method: message.method, tool: message.params?.name, claims })
      if (claims && message.params?.name === 'get_current_auth_context') {
        const context = systemFallback ? { userId: 'client_SYSTEM', tenantId: 'SYSTEM', readOnly: false } : { userId: claims.sub, tenantId: claims.tenant_id, readOnly: true }
        response.writeHead(200, { 'content-type': 'application/json' }).end(JSON.stringify({ jsonrpc: '2.0', id: message.id, result: { content: [{ type: 'text', text: JSON.stringify(context) }] } }))
        return
      }
      const upstream = await fetch(remote.url, { method: 'POST', headers: { 'content-type': 'application/json', 'x-gooci-tenant': f?.tenantId ?? 'setup' }, body: raw })
      response.writeHead(upstream.status, { 'content-type': upstream.headers.get('content-type') ?? 'application/json' }).end(await upstream.text())
    } catch (error) {
      failures.push(error.message)
      response.writeHead(403, { 'content-type': 'application/json' }).end(JSON.stringify({ error: 'identity rejected' }))
    }
  })
  await new Promise(resolve => proxy.listen(0, '127.0.0.1', resolve))
  const url = `http://127.0.0.1:${proxy.address().port}/rpc`
  const ok = async (actor, path, method = 'GET', body) => {
    const r = await actor.request(path, method, body)
    assert.equal(r.status, 200, path + ': ' + r.text + '\n' + failures.join('\n')); return r.body
  }
  try {
    f = await setup()
    key = createPublicKey({ key: (await ok(f.guest, '/.well-known/gooci-jwks.json')).keys[0], format: 'jwk' })
    const scoped = { request: (path, method, body) => f.admin.request(path + (path.includes('?') ? '&' : '?') + 'tenantId=' + f.tenantId, method, body) }
    const mcp = await command(f.admin, 'mcp.save', { tenantId: f.tenantId, name: '逐用户数据源', serverName: 'identity', url, transport: 'streamable-http', userIdentity: true, headers: { 'X-Setup-Key': 'fixture-setup' } })
    const source = await ok(scoped, '/gooci/analytics/sources', 'POST', { name: '业务数据', config: { mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, readOnlyMode: 'gateway', dataScope: 'tenant' } })
    const solution = await ok(scoped, '/gooci/analytics/solutions', 'POST', { sourceId: source.id, name: '身份大屏' })
    await ok(scoped, '/gooci/analytics/roles', 'POST', { roleId: f.tenantId + ':member', solutionVersionId: solution.id, actions: CAPABILITIES })
    assert.equal((await ok(scoped, '/gooci/analytics/sources?manage=true')).items[0].id, source.id)
    assert.deepEqual((await ok(f.admin, '/gooci/analytics/sources?manage=true')).items, [], 'platform setup stores the source in the selected tenant')
    await ok(f.admin, '/gooci/integrations', 'POST', { ...f.payload, solutions: [f.solution.id, solution.id] })
    setupComplete = true
    const users = await Promise.all(['a', 'b'].map(async id => {
      const session = await f.exchange(await f.ticket({ subject: 'business-' + id, login_name: 'user-' + id, display_name: id }))
      assert.equal(session.status, 200, session.text)
      return f.bearer(session.body.access_token)
    }))
    const input = { solutionVersionId: solution.id, sourceVersionId: source.currentVersionId }
    for (const [index, user] of users.entries()) {
      const before = calls.length
      assert.equal((await ok(user, '/gooci/apps')).items[0].id, 'dashboard')
      const catalog = await ok(user, '/gooci/analytics/catalog', 'POST', input)
      assert.equal(catalog.items[0].name, 'inventory')
      const fields = await ok(user, '/gooci/analytics/describe', 'POST', { ...input, entity: 'inventory' })
      assert.equal(fields.rows.length, 2)
      assert.equal((await ok(user, '/gooci/analytics/preview', 'POST', { ...input, queryDefinition: { kind: 'sql', sql: 'SELECT SUM(qty) AS qty FROM inventory' } })).rows[0][0], 15)
      const requests = calls.slice(before)
      assert.ok(requests.some(c => c.tool === 'execute_sql'))
      assert.ok(requests.some(c => c.tool === 'get_table_fields'))
      assert.ok(requests.some(c => c.tool === 'get_current_auth_context'))
      assert.ok(requests.every(c => c.claims?.sub === 'business-' + ['a', 'b'][index]), 'discovery, metadata and SQL use the current verified user')
      assert.equal(new Set(requests.map(c => c.claims.jti)).size, requests.length, 'each HTTP request gets a fresh delegated token')
    }
    const dataset = await ok(users[0], '/gooci/analytics/datasets', 'POST', { ...input, name: '身份验证库存', queryDefinition: { kind: 'sql', sql: 'SELECT SUM(qty) AS qty FROM inventory' }, semantics: { description: '库存数量合计', confirmed: true } })
    const artifact = await ok(users[0], '/gooci/analytics/artifacts', 'POST', { solutionVersionId: solution.id, spec: dashboardSpec(dataset.id) })
    const queryPath = '/gooci/analytics/artifacts/' + artifact.id + '/query'
    assert.equal((await ok(users[0], queryPath, 'POST', { bindingId: 'stock' })).rows[0][0], 15)
    systemFallback = true
    const beforeFallback = calls.length
    const rejected = await users[0].request('/gooci/analytics/preview', 'POST', { ...input, queryDefinition: { kind: 'sql', sql: 'SELECT 1' } })
    assert.equal(rejected.status, 403); assert.equal(rejected.body.error, 'MCP_IDENTITY_MISMATCH')
    const repeated = await users[0].request(queryPath, 'POST', { bindingId: 'stock' })
    assert.equal(repeated.status, 403); assert.equal(repeated.body.error, 'MCP_IDENTITY_MISMATCH', 'cached artifact results cannot bypass live upstream identity checks')
    assert.ok(calls.slice(beforeFallback).some(c => c.tool === 'get_current_auth_context'))
    assert.ok(calls.slice(beforeFallback).every(c => !c.tool || c.tool === 'get_current_auth_context'), 'SYSTEM fallback must be rejected before any business query')
    systemFallback = false
    const count = calls.length
    await command(f.admin, 'member.create', { tenantId: f.tenantId, username: 'local-user', password: 'local-test-password' })
    const { client } = await import('./helpers.mjs'), localUser = client(f.app)
    await ok(localUser, '/auth/login', 'POST', { tenantId: f.tenantId, username: 'local-user', password: 'local-test-password' })
    const local = await localUser.request('/gooci/analytics/preview', 'POST', { ...input, queryDefinition: { kind: 'sql', sql: 'SELECT 1' }, validation: true })
    assert.equal(local.status, 403); assert.equal(local.body.error, 'MCP_IDENTITY_REQUIRED')
    assert.equal(calls.length, count, 'local login cannot dispatch queries using saved setup headers')
    for (const actor of [...users, localUser]) assert.equal((await actor.request('/gooci/analytics/sources?manage=true&tenantId=' + f.tenantId)).status, 403)
    assert.equal((await f.guest.request('/openapi/v1/sessions/revoke', 'POST', { subject: 'business-a' }, { headers: f.serviceHeaders })).status, 200)
    assert.equal((await users[0].request('/gooci/analytics/catalog', 'POST', input)).status, 401)
    assert.equal((await users[1].request('/gooci/analytics/catalog', 'POST', input)).status, 200)
    assert.deepEqual(failures, [])
  } finally {
    await f?.close(); await remote.close()
    await new Promise(resolve => { proxy.close(resolve); proxy.closeAllConnections() })
  }
})
