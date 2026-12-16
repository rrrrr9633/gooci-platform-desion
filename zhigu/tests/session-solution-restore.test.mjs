import test from 'node:test'
import assert from 'node:assert/strict'
import { setup, command } from './integration-fixtures.mjs'
import { client, startApp } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'

for (const embedded of [false, true]) {
  test(`${embedded ? 'embedded' : 'ordinary'} sessions retain the selected solution on adoption and restart`, { timeout: 90000 }, async () => {
    const f = await setup()
    let restarted
    try {
      await command(f.admin, 'tenant.grants', { tenantId: f.tenantId, resources: ['preset:standard', 'preset:minimal'] })
      const second = await command(f.admin, 'solution.publish', { tenantId: f.tenantId, name: '精简助手', preset: 'preset:minimal', tools: [], mcps: [] })
      const solutions = [f.solution.id, second.id]
      await command(f.admin, 'tenant.solutions', { tenantId: f.tenantId, solutions, includeDependencies: true })
      await command(f.admin, 'role.permissions', { tenantId: f.tenantId, roleId: f.tenantId + ':member', solutions })
      assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, solutions })).status, 200)
      let member, token, cookie
      if (embedded) {
        const login = await f.exchange(await f.ticket())
        assert.equal(login.status, 200, login.text)
        token = login.body.access_token
        member = f.bearer(token)
      } else {
        await command(f.admin, 'member.create', { tenantId: f.tenantId, username: 'operator', password: 'restore-test-password', roles: [f.tenantId + ':member'] })
        member = client(f.app)
        assert.equal((await member.request('/auth/login', 'POST', { tenantId: f.tenantId, username: 'operator', password: 'restore-test-password' })).status, 200)
        cookie = member.cookie
      }
      assert.equal((await member.request('/gooci/rbac/selection', 'POST', { versionId: f.solution.id })).status, 200)
      const workspace = success(await rpc(member, 'workspace/initializeDefault')).workspace
      const create = request => rpc(member, 'session/create', { request: { workspaceId: workspace.workspaceId, ...request } })
      const first = success(await create({}))
      assert.equal(first.agentPreset, 'gooci:' + f.solution.id)
      const selected = 'gooci:' + second.id
      assert.equal(success(await rpc(member, 'agentPresets/select', { agentId: first.sessionId, agentPreset: selected })), selected)
      const expected = { sessionId: first.sessionId, agentPreset: selected }
      assert.deepEqual(success(await create({ sessionId: first.sessionId })), expected, 'adoption retains the explicitly selected solution, not the default')
      const conflict = await create({ sessionId: first.sessionId, agentPreset: first.agentPreset })
      assert.equal(conflict.ok, false, 'create cannot replace an existing solution binding')
      assert.match(conflict.error.message, /会话已绑定其他方案版本/)
      assert.deepEqual(success(await create({ sessionId: first.sessionId })), expected)
      assert.equal(success(await create({})).agentPreset, first.agentPreset, 'new sessions still use the default solution')

      const adminCookie = f.admin.cookie
      await f.app.close()
      restarted = await startApp(f.home)
      const restored = client(restarted, cookie)
      member = embedded ? {
        request: (path, method, body) => restored.request(path, method, body, { headers: { authorization: 'Bearer ' + token } }),
        diagnostics: restored.diagnostics,
      } : restored
      assert.deepEqual(success(await create({ sessionId: first.sessionId })), expected, 'cold adoption retains the persisted selection')
      await command(client(restarted, adminCookie), 'role.permissions', { tenantId: f.tenantId, roleId: f.tenantId + ':member', solutions: [f.solution.id] })
      const revoked = await create({ sessionId: first.sessionId })
      assert.equal(revoked.ok, false, 'revoked solutions cannot be restored through the default')
      assert.match(revoked.error.message, /没有此方案/)
    } finally { await restarted?.close(); await f.close() }
  })
}
