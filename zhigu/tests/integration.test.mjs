import test from 'node:test'
import assert from 'node:assert/strict'
import { setup, random } from './integration-fixtures.mjs'
import { rpc, success } from './native-fixtures.mjs'
import WebSocket from 'ws'
import { randomUUID } from 'node:crypto'

test('integration: short upstream login names enroll and reuse isolated members', { timeout: 90000 }, async () => {
  const f = await setup()
  try {
    const admin = await f.exchange(await f.ticket())
    assert.equal(admin.status, 200, admin.text)
    for (const login_name of ['dw', 'x', 'a'.repeat(64)]) {
      const user = { subject: 'external-' + login_name, login_name, display_name: login_name }
      const ticket = await f.ticket(user)
      assert.equal(ticket.status, 200, ticket.text)
      const first = await f.exchange(ticket)
      assert.equal(first.status, 200, first.text)
      assert.equal(first.body.created, true)
      assert.equal(first.body.user.username, login_name)
      assert.equal(first.body.user.role, 'user')
      assert.equal(first.body.user.tenantAdmin, false)
      assert.notEqual(first.body.user.userId, admin.body.user.userId)
      const again = await f.exchange(await f.ticket({ ...user, login_name: login_name.toUpperCase() }))
      assert.equal(again.status, 200, again.text)
      assert.equal(again.body.created, false)
      assert.equal(again.body.user.userId, first.body.user.userId)
      const conflict = await f.exchange(await f.ticket({ ...user, subject: user.subject + '-other' }))
      assert.equal(conflict.status, 409)
      assert.equal(conflict.body.error, 'IDENTITY_CONFLICT')
      const member = f.bearer(first.body.access_token)
      const workspace = success(await rpc(member, 'workspace/initializeDefault')).workspace
      const session = success(await rpc(member, 'session/create', { request: {
        workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + f.solution.id,
      } }))
      assert.ok(session.sessionId)
    }
    for (const login_name of ['', 'a'.repeat(65), 'a b', 'a/b', 123, null]) {
      const rejected = await f.ticket({ subject: 'invalid', login_name, display_name: 'Invalid' })
      assert.equal(rejected.status, 400)
      assert.equal(rejected.body.error, 'INVALID_USER')
    }
  } finally { await f.close() }
})

test('integration: enrollment, default roles, isolated native runtime, replay, conflicts, disable and rotation', { timeout: 90000 }, async () => {
  const f = await setup('http://192.168.0.223:18080')
  try {
    for (const origin of ['file://local', 'http://*.example', 'http://user:secret@example.com', 'http://example.com/path', 'http://example.com?token=x', 'http://example.com#fragment']) {
      const invalid = await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, origins: [origin] })
      assert.equal(invalid.status, 400, origin)
      assert.equal(invalid.body.error, 'INVALID_ORIGIN')
    }
    assert.equal((await f.guest.request('/openapi/v1/embed/tickets', 'POST', {})).status, 401)
    assert.equal((await f.ticket(undefined, { external_tenant: 'other' })).status, 403)
    assert.equal((await f.ticket(undefined, { parent_origin: 'https://attacker.example' })).status, 403)
    const t = await f.ticket(); assert.equal(t.status, 200, t.text)
    assert.equal((await f.exchange({ ...t, verifier: random() })).status, 401)
    const first = await f.exchange(t); assert.equal(first.status, 200, first.text)
    assert.equal(first.body.created, true); assert.equal(first.body.user.role, 'user'); assert.equal(first.body.user.tenantAdmin, false)
    assert.deepEqual(first.body.user.roleIds, [f.tenantId + ':member']); assert.equal(first.headers.get('set-cookie'), null)
    assert.equal((await f.exchange(t)).status, 401)
    const duplicates = await Promise.all([f.ticket(), f.ticket()]); const responses = await Promise.all(duplicates.map(f.exchange))
    assert.ok(responses.every(r => r.status === 200 && !r.body.created && r.body.user.userId === first.body.user.userId))
    const member = f.bearer(first.body.access_token)
    assert.equal((await member.request('/auth/me')).body.user.userId, first.body.user.userId)
    const settings = success(await rpc(member, 'settings/describe'))
    assert.equal(settings.writable, false)
    assert.deepEqual(settings.namespaces.map(row => row.ns), ['ui-settings-general'])
    assert.equal(settings.namespaces[0].autoGenerate, false)
    for (const method of ['update', 'replace', 'mutate', 'openSettingsDocument']) {
      const denied = await member.request('/api/settings/' + method, 'POST', {
        type: 'client-request', rpcId: randomUUID(), method: 'settings/' + method,
        payload: { args: { ns: 'ui-settings-general', patch: { welcomeNoticeVersion: 'not-allowed' } } },
      })
      assert.equal(denied.status, 403); assert.equal(denied.body.error, 'EMBED_SCOPE')
    }
    const mismatched = await member.request('/api/settings/describe', 'POST', {
      type: 'client-request', rpcId: randomUUID(), method: 'settings/update',
      payload: { args: { ns: 'ui-settings-general', patch: { welcomeNoticeVersion: 'not-allowed' } } },
    })
    assert.ok(mismatched.status >= 400 || mismatched.body.result?.ok === false, 'Read endpoint cannot carry a settings write')
    const afterDeniedWrite = success(await rpc(member, 'settings/describe')).namespaces[0]
    assert.deepEqual(afterDeniedWrite.value, settings.namespaces[0].value)
    assert.equal(afterDeniedWrite.revision, settings.namespaces[0].revision)
    assert.equal((await member.request('/auth/tenant', 'POST', { tenantId: f.tenantId })).status, 403)
    assert.equal((await member.request('/gooci/rbac/platform')).status, 403)
    assert.deepEqual((await member.request('/gooci/rbac/solutions')).body.items.map(r => r.id), [f.solution.id])
    assert.equal((await f.exchange(await f.ticket({ subject: 'user-2', login_name: 'superadmin', display_name: '冒名' }))).status, 409)
    assert.equal((await f.guest.request('/auth/login', 'POST', { tenantId: f.tenantId, username: 'superadmin', password: 'integration-test-password' })).status, 401)
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, defaultRoles: [f.tenantId + ':admin'] })).status, 403)
    const workspace = success(await rpc(member, 'workspace/initializeDefault')).workspace
    assert.ok(workspace.path.includes('/apps/' + f.integration.clientId))
    const presets = success(await rpc(member, 'agentPresets/list')); assert.equal(presets.presets[0].id, 'gooci:' + f.solution.id)
    const sessionId = success(await rpc(member, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: presets.presets[0].id } })).sessionId
    assert.ok(sessionId)
    const terminal = await rpc(member, 'terminal/create', { agentId: sessionId, request: { id: 'embedded-terminal', cols: 80, rows: 24 } })
    assert.equal(terminal.ok, false); assert.match(terminal.error.message, /MCP/)
    const wsTicket = (await member.request('/embed-api/v1/ws-ticket', 'POST')).body.ticket
    const socket = new WebSocket(f.app.url.replace('http:', 'ws:') + '/api/remote.mux?gooci_ws=' + wsTicket, { origin: f.app.url })
    await new Promise((resolve, reject) => { socket.once('open', resolve); socket.once('error', reject) }); socket.close()
    await f.guest.request('/openapi/v1/users/status', 'POST', { subject: 'user-1', disabled: true }, { headers: f.serviceHeaders })
    assert.equal((await member.request('/auth/me')).status, 401)
    assert.equal((await f.exchange(await f.ticket())).status, 403)
    await f.guest.request('/openapi/v1/users/status', 'POST', { subject: 'user-1', disabled: false }, { headers: f.serviceHeaders })
    const again = await f.exchange(await f.ticket()); assert.equal(again.status, 200)
    const rotated = await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, clientId: f.integration.clientId, rotateSecret: true })
    assert.equal(rotated.status, 200, rotated.text); assert.notEqual(rotated.body.clientSecret, f.integration.clientSecret)
    assert.equal((await f.ticket()).status, 401)
    assert.equal((await f.bearer(again.body.access_token).request('/auth/me')).status, 401)
    assert.doesNotMatch((await f.admin.request('/gooci/integrations?tenantId=' + f.tenantId)).text, new RegExp(rotated.body.clientSecret))
  } finally { await f.close() }
})

test('integration: expiry, cross-application isolation and persisted identity survive restart', { timeout: 90000 }, async () => {
  const { DatabaseSync } = await import('node:sqlite')
  const { join } = await import('node:path')
  const { startApp, client } = await import('./helpers.mjs')
  const { challenge } = await import('./integration-fixtures.mjs')
  const f = await setup(); let restarted
  const db = new DatabaseSync(join(f.home, 'gooci/gooci.sqlite'))
  try {
    const expired = await f.ticket(); db.prepare('UPDATE integration_tickets SET expires_at=0').run()
    assert.equal((await f.exchange(expired)).status, 401)
    const a = await f.exchange(await f.ticket()), member = f.bearer(a.body.access_token)
    const app2 = (await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, create: true, clientId: 'second-app', name: 'Second app' })).body
    const verifier = random(), nonce = random()
    const ticket = await f.guest.request('/openapi/v1/embed/tickets', 'POST', { user: { subject: 'user-1', login_name: 'superadmin', display_name: 'User' }, external_tenant: 'ai-demo1', parent_origin: f.payload.origins[0], external_session_id: 'other-login', embed_nonce: nonce, code_challenge: challenge(verifier), code_challenge_method: 'S256' }, { headers: { authorization: 'Basic ' + Buffer.from(app2.clientId + ':' + app2.clientSecret).toString('base64') } })
    const b = await f.exchange({ ...ticket, verifier, nonce }); assert.equal(b.status, 200, b.text); assert.equal(b.body.created, false)
    assert.equal(a.body.user.userId, b.body.user.userId)
    const second = f.bearer(b.body.access_token)
    const wa = success(await rpc(member, 'workspace/initializeDefault')).workspace
    const wb = success(await rpc(second, 'workspace/initializeDefault')).workspace
    assert.notEqual(wa.path, wb.path)
    const sessionId = success(await rpc(member, 'session/create', { request: { workspaceId: wa.workspaceId, agentPreset: 'gooci:' + f.solution.id } })).sessionId
    const denied = await rpc(second, 'session/page', { request: { address: { kind: 'session', sessionId }, throughSeq: -1 } })
    assert.equal(denied.ok, false); assert.notEqual(denied.error.code, 'gateway/bad-request')
    const key = (await f.guest.request('/.well-known/gooci-jwks.json')).body
    db.close(); await f.app.close()
    restarted = await startApp(f.home, { GOOCI_ADMIN_PASSWORD: 'integration-test-password' })
    const restored = client(restarted)
    assert.deepEqual((await restored.request('/.well-known/gooci-jwks.json')).body, key)
    assert.equal((await restored.request('/auth/me', 'GET', undefined, { headers: { authorization: 'Bearer ' + a.body.access_token } })).body.user.userId, a.body.user.userId)
  } finally { if (db.isOpen) db.close(); await restarted?.close(); await f.close() }
})
