import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { bootstrapAdmin } from '../packages/gooci-dsh-auth-plugin/src/bootstrap.mjs'
import { RuntimeAccess } from '../packages/gooci-dsh-access-control-plugin/src/runtime.mjs'
import { AccessControl } from '../packages/gooci-dsh-access-control-plugin/src/service.mjs'

test('embedded analytics uses granted capabilities without exposing local or raw MCP tools', () => {
  const access = new RuntimeAccess({}, { tenantId: 'tenant', userId: 'user', integration: { clientId: 'aios' } })
  const resources = [
    { id: 'source', config: { toolName: 'data_source_list' } },
    { id: 'create', config: { toolName: 'artifact_create_draft' } },
    { id: 'ask', config: { toolName: 'ask_user_question' } },
    { id: 'shell', config: { toolName: 'bash' } },
    { id: 'file', config: { toolName: 'read' } },
    { id: 'mcp', config: { toolName: 'mcp__sql', mcpId: 'sql' } },
  ]
  access.snapshot = { resources }
  const manifest = { tools: resources.map(r => r.id), snapshots: {}, analytics: {} }
  const solution = { manifest, capabilities: ['source:explore'] }
  assert.deepEqual(access.toolNames(solution), ['data_source_list', 'ask_user_question'])
  solution.capabilities = ['artifact:create']
  assert.deepEqual(access.toolNames(solution), ['artifact_create_draft', 'ask_user_question'])
  solution.capabilities = []
  assert.deepEqual(access.toolNames(solution), ['ask_user_question'])
  delete manifest.analytics
  assert.deepEqual(access.toolNames(solution), ['ask_user_question', 'mcp__sql'], 'ordinary embedded schemes remain MCP-only')
})

test('tenant RBAC bounds delegation, preserves global identity and revokes pinned solutions', async () => {
  const store = await SqliteStore.open(':memory:')
  try {
    await bootstrapAdmin(store, { password: 'rbac-storage-test-password' })
    const admin = await store.getPrincipal((await store.getSuperAdmin()).id)
    const write = (command, body, actor = admin) => store.rbacWrite(actor, command, body)
    const a = (await write('tenant.create', { name: '甲公司' })).tenantId
    const b = (await write('tenant.create', { name: '乙公司' })).tenantId
    const aliceId = (await write('member.create', { tenantId: a, username: 'alice', passwordHash: 'hash', roles: [`${a}:admin`] })).userId
    let alice = await store.getPrincipal(aliceId, a)
    assert.equal(alice.tenantAdmin, true)
    assert.equal((await store.accessSnapshot(alice)).solutions.length, 0, 'new tenants have no implicit capability')
    await assert.rejects(write('role.create', { tenantId: b, name: '越权' }, alice), /其他租户/)
    await assert.rejects(write('tenant.grants', { tenantId: a, resources: ['preset:minimal'] }, alice), /平台管理员/)
    await assert.rejects(write('solution.publish', { tenantId: a, name: '越权方案', preset: 'preset:minimal', tools: ['tool:bash'] }, alice), /未授予/)
    await write('tenant.grants', { tenantId: a, resources: ['preset:minimal', 'tool:bash'] })
    const first = await write('solution.publish', { tenantId: a, name: '订单查询', preset: 'preset:minimal', tools: ['tool:bash'] }, alice)
    const second = await write('solution.publish', { tenantId: a, solutionId: first.solutionId, name: '订单查询', preset: 'preset:minimal', tools: [] }, alice)
    assert.equal(second.version, 2)
    const role = (await write('role.create', { tenantId: a, name: '订单专员' }, alice)).id
    await write('role.permissions', { tenantId: a, roleId: role, solutions: [first.id] }, alice)
    await assert.rejects(write('role.permissions', { tenantId: b, roleId: role, solutions: [first.id] }), /角色不存在/)
    const bobId = (await write('member.create', { tenantId: a, username: 'bob', passwordHash: 'hash', roles: [role] }, alice)).userId
    const bob = await store.getPrincipal(bobId, a)
    assert.deepEqual((await store.accessSnapshot(bob)).solutions.map(row => row.id), [first.id])
    await store.bindNativeSession(bob, 'same-session-id', first.id)
    await assert.rejects(store.bindNativeSession(bob, 'same-session-id', second.id), /没有此方案/)
    const bobB = await write('member.add', { tenantId: b, sourceTenantId: a, username: 'bob', roles: [`${b}:member`] })
    assert.equal(bobB.userId, bobId)
    assert.equal(await store.nativeSessionBinding(await store.getPrincipal(bobId, b), 'same-session-id'), undefined)
    await assert.rejects(write('member.update', { tenantId: a, userId: aliceId, disabled: true }, alice), /最后一位/)
    await store.putSession({ tokenHash: 'a', userId: bobId, tenantId: a, createdAt: 1, expiresAt: Date.now() + 10000 })
    await store.putSession({ tokenHash: 'b', userId: bobId, tenantId: b, createdAt: 1, expiresAt: Date.now() + 10000 })
    await write('member.update', { tenantId: a, userId: bobId, disabled: true }, alice)
    assert.equal(await store.getSession('a', Date.now()), undefined)
    assert.ok(await store.getSession('b', Date.now()))
    assert.equal((await store.findUser('bob', a)).disabled, false)
    await write('member.update', { tenantId: a, userId: bobId, disabled: false }, alice)
    await write('tenant.grants', { tenantId: a, resources: ['preset:minimal'] })
    assert.equal((await store.accessSnapshot(bob)).solutions[0].available, false)
    assert.deepEqual((await store.nativeSessionBinding(bob, 'same-session-id')).versionId, first.id)
    const audit = await store.rbacRead(alice, 'audit')
    assert.ok(audit.some(row => row.action === 'role.permissions'))
    assert.doesNotMatch(JSON.stringify(audit), /passwordHash/)
  } finally { await store.close() }
})

test('platform delivery atomically grants exact dependencies and copies scoped solutions without changing their owner', async () => {
  const store = await SqliteStore.open(':memory:')
  try {
    await bootstrapAdmin(store, { password: 'delivery-storage-test-password' })
    const admin = await store.getPrincipal((await store.getSuperAdmin()).id)
    const write = (command, body, actor = admin) => store.rbacWrite(actor, command, body)
    const tenantId = (await write('tenant.create', { name: 'lowcode' })).tenantId
    const emptyId = (await write('tenant.create', { name: '失败回滚' })).tenantId
    const source = await write('solution.publish', { tenantId: admin.tenantId, name: '只能对话', preset: 'preset:minimal', tools: [] })
    const original = (await store.rbacRead(admin, 'platform')).solutions.find(item => item.id === source.id)
    await assert.rejects(write('tenant.solutions', { tenantId, solutions: ['native-minimal-v1'] }), /同时授予所需资源/)
    await assert.rejects(write('tenant.solutions', { tenantId, solutions: [source.id], includeDependencies: true }), /副本交付/)
    assert.equal((await store.rbacRead(admin, 'tenant', { tenantId })).resources.length, 0)
    const delivery = await write('tenant.solutions', { tenantId, solutions: [source.id], includeDependencies: true, copyTenantSolutions: true })
    assert.deepEqual(delivery.grantedResources, ['preset:minimal'])
    assert.equal(delivery.copiedSolutions[0].sourceId, source.id)
    const target = await store.rbacRead(admin, 'tenant', { tenantId })
    const copy = target.solutions[0]
    assert.notEqual(copy.id, source.id)
    assert.equal(copy.tenantId, tenantId)
    assert.deepEqual(copy.manifest, original.manifest)
    assert.deepEqual(target.resources.map(item => item.id), ['preset:minimal'])
    assert.deepEqual((await store.rbacRead(admin, 'platform')).solutions.find(item => item.id === source.id), original)
    const repeat = await write('tenant.solutions', { tenantId, solutions: [source.id, copy.id], includeDependencies: true, copyTenantSolutions: true })
    assert.deepEqual(repeat.copiedSolutions, [])
    assert.equal((await store.rbacRead(admin, 'tenant', { tenantId })).solutions.length, 1)
    const userId = (await write('member.create', { tenantId, username: 'lowcode001', passwordHash: 'hash' })).userId
    const member = await store.getPrincipal(userId, tenantId)
    assert.equal((await store.accessSnapshot(member)).solutions.length, 0, 'Delivery still requires role authorization')
    await write('role.permissions', { tenantId, roleId: tenantId + ':member', solutions: [copy.id] })
    assert.equal((await store.accessSnapshot(member)).solutions[0].available, true)
    assert.deepEqual((await store.accessSnapshot(member)).solutions[0].manifest.tools, [])
    await assert.rejects(write('tenant.solutions', { tenantId, solutions: [source.id], includeDependencies: true, copyTenantSolutions: true }, member), /平台管理员/)
    await write('tenant.grants', { tenantId: emptyId, resources: ['tool:read'] })
    await write('resource.status', { id: 'tool:bash', disabled: true })
    const auditCount = (await store.rbacRead(admin, 'audit', { tenantId: emptyId })).length
    await assert.rejects(write('tenant.solutions', { tenantId: emptyId, solutions: ['native-minimal-v1'], includeDependencies: true }), /bash.*不可用/)
    const unchanged = await store.rbacRead(admin, 'tenant', { tenantId: emptyId })
    assert.deepEqual(unchanged.resources.map(item => item.id), ['tool:read'])
    assert.equal(unchanged.solutions.length, 0)
    assert.equal((await store.rbacRead(admin, 'audit', { tenantId: emptyId })).length, auditCount)
  } finally { await store.close() }
})

test('final tool guard cannot be bypassed by approvals, missing identity or invalidated policy', async () => {
  let epoch = 1
  const solution = { id: 'version-1', available: true, manifest: { tools: ['query'], mcps: [], snapshots: { query: { config: { toolName: 'query_orders' } } } } }
  const authority = { get epoch() { return epoch }, snapshot: async () => ({ platform: false, revision: epoch, solutions: [solution], bindings: [] }), subscribe: () => () => {}, store: { appendAudit: async () => {} } }
  const access = new RuntimeAccess(authority, { tenantId: randomUUID(), userId: randomUUID() })
  const events = new Map(); let guard
  const ctx = { provide: () => {}, effect: fn => fn(), on: (name, fn) => events.set(name, fn), tools: { guard: fn => { guard = fn; return () => {} } }, agentPresets: { composedPreset: () => 'gooci:version-1', credentialCurrent: () => true } }
  access.install(ctx)
  const exec = { token: {}, name: 'query_orders', agent: { ctx: {} } }
  assert.equal((await events.get('tools/pre-execute')(exec, async () => ({ kind: 'allow' }))).kind, 'allow')
  assert.equal(guard(exec), undefined)
  epoch++
  assert.match(guard(exec), /授权已变更/)
  assert.equal((await events.get('tools/pre-execute')({ token: {}, name: 'delete_orders', agent: { ctx: {} } }, async () => ({ kind: 'allow' }))).kind, 'deny')
  assert.equal((await events.get('tools/pre-execute')({ token: {}, name: 'query_orders' }, async () => ({ kind: 'allow' }))).kind, 'deny')
  assert.match(guard({ token: {} }), /授权已变更/)
})

test('a child model call cannot use another authorized solution to bypass revocation of its inherited solution', async () => {
  let binding
  const authority = new AccessControl({ goociStore: { accessSnapshot: async () => ({ platform: false, solutions: [{ id: 'revoked', available: false }, { id: 'allowed', available: true }] }), nativeSessionBinding: async () => binding } }, Buffer.alloc(32))
  assert.equal(await authority.modelAllowed({}, 'child', 'gooci:revoked'), false)
  assert.equal(await authority.modelAllowed({}, 'child', 'gooci:allowed'), true)
  binding = { versionId: 'revoked' }
  assert.equal(await authority.modelAllowed({}, 'root', 'gooci:allowed'), false)
})
