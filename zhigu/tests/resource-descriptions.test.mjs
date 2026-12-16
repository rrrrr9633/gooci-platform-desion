import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { bootstrapAdmin } from '../packages/gooci-dsh-auth-plugin/src/bootstrap.mjs'
import { AccessControl } from '../packages/gooci-dsh-access-control-plugin/src/service.mjs'

test('v6 migration adds descriptions without changing resource identities, grants, frozen versions or sessions', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-resource-migration-'))
  const filename = join(root, 'db.sqlite')
  let store
  try {
    store = await SqliteStore.open(filename)
    await bootstrapAdmin(store, { password: 'resource-migration-password' })
    const admin = await store.getPrincipal((await store.getSuperAdmin()).id)
    await store.rbacWrite(admin, 'resource.put', { id: 'tool:custom', kind: 'tool', name: '自定义工具', config: { toolName: 'custom' } })
    await store.bindNativeSession(admin, 'existing-session', 'native-minimal-v1')
    store.db.exec('DROP TABLE integration_native_bindings; DROP TABLE integration_sessions; DROP TABLE integration_tickets; DROP TABLE external_identities; DROP TABLE integration_clients; ALTER TABLE users DROP COLUMN local_login_enabled;')
    // Recreate the exact v6 resources schema, retaining real account and authorization data.
    store.db.exec('PRAGMA foreign_keys=OFF')
    for (const { name } of store.db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND (name LIKE 'analytics_%' OR name='role_solution_capabilities')").all()) store.db.exec('DROP TABLE ' + name)
    store.db.exec('PRAGMA foreign_keys=ON')
    store.db.exec('ALTER TABLE resources DROP COLUMN description_manual; ALTER TABLE resources DROP COLUMN description; PRAGMA user_version=6;')
    const tables = ['resources', 'tenant_grants', 'solution_versions', 'native_session_bindings', 'users', 'memberships']
    const before = Object.fromEntries(tables.map(table => [table, store.db.prepare('SELECT * FROM ' + table).all()]))
    await store.close(); store = await SqliteStore.open(filename)
    assert.equal(store.db.prepare('PRAGMA user_version').get().user_version, 12)
    for (const table of tables) {
      const after = store.db.prepare('SELECT * FROM ' + table).all().map(row => { if (table === 'users') delete row.local_login_enabled; if (table === 'resources') { delete row.description; delete row.description_manual }; return row })
      assert.deepEqual(after, before[table], table)
    }
    const resources = (await store.rbacRead(admin, 'platform')).resources
    assert.ok(resources.filter(row => row.id !== 'tool:custom').every(row => row.description.length > 0))
    assert.equal(resources.find(row => row.id === 'tool:custom').description, '')
    await store.rbacWrite(admin, 'resource.describe', { id: 'tool:bash', description: '本公司终端操作说明。' })
    await store.close(); store = await SqliteStore.open(filename)
    assert.equal((await store.rbacRead(admin, 'platform')).resources.find(row => row.id === 'tool:bash').description, '本公司终端操作说明。')
  } finally { await store?.close(); await rm(root, { recursive: true, force: true }) }
})

test('descriptions validate input, preserve manual edits on discovery, and cannot change authorization or immutable configuration', async () => {
  const store = await SqliteStore.open(':memory:')
  try {
    await bootstrapAdmin(store, { password: 'resource-descriptions-password' })
    const admin = await store.getPrincipal((await store.getSuperAdmin()).id)
    const authority = new AccessControl({ goociStore: store, get: name => name === 'goociTenancy' ? { runtimeMode: 'single' } : undefined }, Buffer.alloc(32))
    const write = (command, body, actor = admin) => authority.write(actor, command, body)
    const resource = async id => (await store.rbacRead(admin, 'platform')).resources.find(row => row.id === id)
    const tenantId = (await store.rbacWrite(admin, 'tenant.create', { name: '描述权限测试' })).tenantId
    const userId = (await store.rbacWrite(admin, 'member.create', { tenantId, username: 'manager', passwordHash: 'hash', roles: [tenantId + ':admin'] })).userId
    const manager = await store.getPrincipal(userId, tenantId)
    const input = { id: 'tool:custom', kind: 'tool', name: '业务查询', description: '  查询业务数据。\n返回汇总结果。  ', config: { toolName: 'custom' } }
    await write('resource.put', input)
    assert.equal((await resource(input.id)).description, input.description.trim())
    await write('resource.put', { ...input, description: undefined })
    assert.equal((await resource(input.id)).description, input.description.trim(), 'An older caller does not clear descriptions')
    const original = await resource(input.id)
    await write('resource.describe', { id: input.id, description: '新的用途说明。' })
    assert.deepEqual(await resource(input.id), { ...original, description: '新的用途说明。' })
    await assert.rejects(write('resource.describe', { id: input.id, description: '越权' }, manager), /平台管理员/)
    await assert.rejects(write('resource.describe', { id: input.id, description: 'x'.repeat(4001) }), /4000/)
    await assert.rejects(write('resource.describe', { id: input.id, description: null }), /4000/)
    await assert.rejects(write('resource.describe', { id: input.id }), /请提供/)
    await assert.rejects(write('resource.describe', { id: 'missing', description: '' }), /资源不存在/)
    await assert.rejects(write('resource.describe', { id: input.id, description: '', config: {} }), /未知|字段|不支持/)
    await assert.rejects(write('resource.put', { ...input, config: { toolName: 'different' } }), /新的资源 ID/)
    await store.rbacWrite(admin, 'tenant.grants', { tenantId, resources: [input.id] })
    assert.equal((await store.rbacRead(manager, 'tenant')).resources[0].description, '新的用途说明。')
    const connection = { scope: 'platform', name: '业务 MCP', description: '业务数据服务。', serverName: 'business', url: 'http://127.0.0.1:1/mcp', transport: 'streamable-http', discoveredTools: [{ name: 'query', toolName: 'mcp__business__query', description: '自动发现的说明。' }] }
    const mcp = await store.rbacWrite(admin, 'mcp.save', connection)
    const toolId = mcp.toolIds[0]
    assert.equal((await resource(toolId)).description, '自动发现的说明。')
    const refresh = description => store.rbacWrite(admin, 'mcp.save', { ...connection, description: undefined, id: mcp.id, discoveredTools: [{ ...connection.discoveredTools[0], description }] })
    await refresh('服务端更新后的说明。')
    assert.equal((await resource(toolId)).description, '服务端更新后的说明。')
    assert.equal((await resource(mcp.id)).description, connection.description)
    await write('resource.describe', { id: toolId, description: '管理员修订的业务说明。' })
    await refresh('下一次发现的说明。')
    assert.equal((await resource(toolId)).description, '管理员修订的业务说明。')
    await write('resource.describe', { id: toolId, description: '' })
    await refresh('仍不得覆盖手工清空。')
    assert.equal((await resource(toolId)).description, '')
    assert.ok((await store.rbacRead(admin, 'audit')).some(row => row.action === 'resource.describe' && row.target === toolId))
  } finally { await store.close() }
})
