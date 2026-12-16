import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { randomUUID } from 'node:crypto'
import { DatabaseSync } from 'node:sqlite'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { migrateRbac } from '../packages/gooci-dsh-storage-sqlite-plugin/src/rbac.mjs'
import { StoreConflict } from '../libs/gooci-dsh-storage/index.mjs'
import { startApp, client } from './helpers.mjs'

test('v4 migration preserves account IDs, hashes, live sessions, roles and native bindings', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-tenant-login-migration-')), path = join(root, 'identity.sqlite')
  let store
  try {
    const db = new DatabaseSync(path)
    db.exec(`
      PRAGMA foreign_keys=ON;
      CREATE TABLE users (id TEXT PRIMARY KEY,username TEXT NOT NULL UNIQUE,password_hash TEXT NOT NULL,disabled INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,role TEXT NOT NULL DEFAULT 'user');
      CREATE UNIQUE INDEX users_single_superadmin ON users(role) WHERE role='superadmin';
      CREATE TABLE tenants (id TEXT PRIMARY KEY,name TEXT NOT NULL,created_at INTEGER NOT NULL);
      CREATE TABLE memberships (user_id TEXT NOT NULL REFERENCES users(id),tenant_id TEXT NOT NULL REFERENCES tenants(id),role TEXT NOT NULL,PRIMARY KEY(user_id,tenant_id));
      CREATE TABLE sessions (token_hash TEXT PRIMARY KEY,user_id TEXT NOT NULL,tenant_id TEXT NOT NULL,expires_at INTEGER NOT NULL,created_at INTEGER NOT NULL,FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id));
      CREATE TABLE login_attempts (key TEXT PRIMARY KEY,window_start INTEGER NOT NULL,attempts INTEGER NOT NULL);
      INSERT INTO users VALUES ('existing-user','operator','existing-hash',0,100,'user');
      INSERT INTO tenants VALUES ('existing-tenant','原客户',100);
      INSERT INTO memberships VALUES ('existing-user','existing-tenant','member');
      INSERT INTO sessions VALUES ('existing-token','existing-user','existing-tenant',2000,100);
    `)
    migrateRbac(db)
    db.exec(`
      INSERT INTO member_roles VALUES ('existing-tenant','existing-user','existing-tenant:admin');
      INSERT INTO native_session_bindings VALUES ('existing-tenant','existing-user','native-session','native-minimal-v1',100);
      INSERT INTO resources(id,kind,name,config) VALUES ('mcp:old','mcp','原连接','{}');
      INSERT INTO tenant_resource_bindings VALUES ('existing-tenant','mcp:old','{}','existing-encrypted-secret');
      INSERT INTO audit_logs(tenant_id,actor_id,action,details,created_at) VALUES ('existing-tenant','existing-user','role.permissions','{}',100);
    `)
    db.close()
    store = await SqliteStore.open(path)
    assert.equal(store.version, 8)
    assert.equal(store.db.prepare('PRAGMA foreign_keys').get().foreign_keys, 1)
    assert.deepEqual(store.db.prepare('PRAGMA foreign_key_check').all(), [])
    assert.equal((await store.findUser('operator', 'existing-tenant')).passwordHash, 'existing-hash')
    const principal = await store.getPrincipal('existing-user', 'existing-tenant')
    assert.equal(principal.tenantAdmin, true)
    assert.equal((await store.getSession('existing-token', 1000)).principal.userId, 'existing-user')
    assert.deepEqual((await store.nativeSessionBinding(principal, 'native-session')).versionId, 'native-minimal-v1')
    assert.equal(store.db.prepare('SELECT secret FROM tenant_resource_bindings').get().secret, 'existing-encrypted-secret')
    assert.equal((await store.rbacRead(principal, 'audit'))[0].action, 'role.permissions')
    assert.ok((await store.accessSnapshot(principal)).solutions.some(item => item.id === 'native-minimal-v1'))
    const seed = tenantId => ({ user: { id: randomUUID(), username: 'operator', passwordHash: 'independent-hash', disabled: false, createdAt: 200 }, tenant: { id: tenantId, name: '新客户', createdAt: 200 } })
    const duplicate = seed('existing-tenant'); duplicate.user.username = 'OPERATOR'
    await assert.rejects(store.createAccount(duplicate), StoreConflict)
    const other = seed('other-tenant'); await store.createAccount(other)
    assert.equal((await store.findUser('operator', 'other-tenant')).id, other.user.id)
    assert.equal((await store.findUser('operator', 'existing-tenant')).id, 'existing-user')
    assert.equal(await store.findUser('operator'), undefined)
    assert.throws(() => store.db.prepare("INSERT INTO memberships(user_id,tenant_id,role,login_name) VALUES ('missing','existing-tenant','member','missing')").run(), /FOREIGN KEY/)
    await store.close(); store = await SqliteStore.open(path)
    assert.equal((await store.getSession('existing-token', 1000)).principal.userId, 'existing-user')
    assert.equal((await store.findUser('operator', 'other-tenant')).passwordHash, 'independent-hash')
  } finally { await store?.close(); await rm(root, { recursive: true, force: true }) }
})

test('tenant login requires scope and isolates duplicate names, passwords, membership links and throttling', { timeout: 60000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-tenant-login-'))
  const password = 'tenant-a-fixture-password', otherPassword = 'tenant-b-fixture-password', nextPassword = 'tenant-a-next-password'
  let app
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app), guest = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    const command = async (name, body) => {
      const result = await admin.request('/gooci/rbac/commands/' + name, 'POST', body)
      assert.equal(result.status, 200, result.text); return result.body
    }
    const a = (await command('tenant.create', { name: '甲客户' })).tenantId
    const b = (await command('tenant.create', { name: '乙客户' })).tenantId
    const c = (await command('tenant.create', { name: '关联客户' })).tenantId
    const first = (await command('member.create', { tenantId: a, username: 'Operator', password })).userId
    const second = (await command('member.create', { tenantId: b, username: 'operator', password: otherPassword })).userId
    assert.notEqual(first, second)
    assert.equal((await admin.request('/gooci/rbac/commands/member.create', 'POST', { tenantId: a, username: 'OPERATOR', password })).status, 409)
    assert.equal((await admin.request('/gooci/rbac/tenant?tenantId=' + a)).body.members.length, 1)
    assert.equal((await admin.request('/gooci/rbac/commands/member.add', 'POST', { tenantId: c, username: 'operator' })).status, 400)
    assert.equal((await admin.request('/gooci/rbac/commands/member.add', 'POST', { tenantId: b, sourceTenantId: a, username: 'operator' })).status, 409)
    assert.equal((await command('member.add', { tenantId: c, sourceTenantId: a, username: 'OPERATOR' })).userId, first)
    await command('member.create', { tenantId: a, username: 'manager', password, roles: [a + ':admin'] })
    const catalog = await guest.request('/auth/login-tenants')
    assert.equal(catalog.status, 200)
    assert.ok(catalog.body.items.some(item => item.tenantId === a && item.name === '甲客户'))
    assert.ok(catalog.body.items.every(item => Object.keys(item).sort().join(',') === 'name,tenantId'))
    assert.equal((await guest.request('/auth/tenants')).status, 401)
    for (const username of ['operator', 'manager']) {
      const denied = await guest.request('/auth/login', 'POST', { username, password })
      assert.equal(denied.status, 401); assert.equal(denied.headers.get('set-cookie'), null)
    }
    assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password, tenantId: '' })).status, 400)
    assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password, tenantId: b })).status, 401)
    assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password: otherPassword, tenantId: a })).status, 401)
    assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password, tenantId: randomUUID() })).status, 401)
    const one = client(app), two = client(app), linked = client(app), manager = client(app)
    assert.equal((await one.request('/auth/login', 'POST', { username: 'operator', password, tenantId: a })).body.user.userId, first)
    assert.equal((await two.request('/auth/login', 'POST', { username: 'operator', password: otherPassword, tenantId: b })).body.user.userId, second)
    assert.equal((await linked.request('/auth/login', 'POST', { username: 'operator', password, tenantId: c })).body.user.userId, first)
    assert.equal((await manager.request('/auth/login', 'POST', { username: 'manager', password, tenantId: a })).body.user.tenantAdmin, true)
    assert.equal((await one.request('/auth/tenant', 'POST', { tenantId: b })).status, 403)
    for (const operation of ['update', 'replace', 'mutate', 'openSettingsDocument']) assert.equal((await one.request('/api/settings/' + operation, 'POST', {})).status, 403)
    assert.equal((await one.request('/auth/password', 'POST', { currentPassword: otherPassword, password: nextPassword })).status, 403)
    assert.equal((await one.request('/auth/password', 'POST', { currentPassword: password, password: nextPassword })).status, 200)
    assert.equal((await linked.request('/auth/me')).status, 401)
    assert.equal((await two.request('/auth/me')).status, 200)
    assert.equal((await one.request('/auth/login', 'POST', { username: 'operator', password: nextPassword, tenantId: a })).body.user.userId, first)
    assert.equal((await two.request('/auth/login', 'POST', { username: 'operator', password: otherPassword, tenantId: b })).body.user.userId, second)
    await command('tenant.status', { tenantId: c, disabled: true })
    assert.ok(!(await guest.request('/auth/login-tenants')).body.items.some(item => item.tenantId === c))
    assert.equal((await linked.request('/auth/login', 'POST', { username: 'operator', password: nextPassword, tenantId: c })).status, 401)
    for (let i = 0; i < 10; i++) assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password, tenantId: a })).status, 401)
    assert.equal((await guest.request('/auth/login', 'POST', { username: 'operator', password: nextPassword, tenantId: a })).status, 429)
    assert.equal((await two.request('/auth/login', 'POST', { username: 'operator', password: otherPassword, tenantId: b })).status, 200)
  } finally { await app?.close(); await rm(home, { recursive: true, force: true }) }
})
