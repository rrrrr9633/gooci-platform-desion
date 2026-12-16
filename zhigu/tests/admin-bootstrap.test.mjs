import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdtemp, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { DatabaseSync } from 'node:sqlite'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { bootstrapAdmin } from '../packages/gooci-dsh-auth-plugin/src/bootstrap.mjs'
import { verifyPassword } from '../packages/gooci-dsh-auth-plugin/src/password.mjs'
import { startApp } from './helpers.mjs'

const password = 'bootstrap-test-long-password'
test('initial admin requires an environment password, is idempotent and never promotes a normal account', async () => {
  const store = await SqliteStore.open(':memory:')
  try {
    await assert.rejects(bootstrapAdmin(store), /GOOCI_ADMIN_PASSWORD/)
    assert.equal(await store.getSuperAdmin(), undefined)
    const tenant = { id: randomUUID(), name: '组织', createdAt: Date.now() }
    await store.createAccount({ user: { id: randomUUID(), username: 'admin', passwordHash: 'ordinary-user-hash', disabled: false, createdAt: Date.now() }, tenant })
    assert.equal((await store.findUser('admin', tenant.id)).role, 'user')
    assert.equal(await bootstrapAdmin(store, { password }), true)
    const first = await store.getSuperAdmin()
    assert.equal(first.username, 'admin')
    assert.notEqual(first.id, (await store.findUser('admin', tenant.id)).id)
    assert.equal((await store.findUser('admin', tenant.id)).role, 'user')
    assert.equal(await verifyPassword(password, first.passwordHash), true)
    assert.equal(await bootstrapAdmin(store), false)
    assert.equal(await bootstrapAdmin(store, { password: 'other-initial-password' }), false)
    assert.equal((await store.getSuperAdmin()).passwordHash, first.passwordHash)
  } finally { await store.close() }
})

test('schema v2 upgrades ordinary accounts and live sessions without granting admin privileges', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-admin-migration-'))
  const filename = join(root, 'db.sqlite')
  let store
  try {
    const db = new DatabaseSync(filename)
    db.exec(`
      CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, password_hash TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL);
      CREATE TABLE tenants (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL);
      CREATE TABLE memberships (user_id TEXT NOT NULL REFERENCES users(id), tenant_id TEXT NOT NULL REFERENCES tenants(id), role TEXT NOT NULL, PRIMARY KEY(user_id,tenant_id));
      CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, tenant_id TEXT NOT NULL, expires_at INTEGER NOT NULL, created_at INTEGER NOT NULL, FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id));
      CREATE TABLE login_attempts (key TEXT PRIMARY KEY, window_start INTEGER NOT NULL, attempts INTEGER NOT NULL);
      INSERT INTO users VALUES ('u1','old-user','existing-hash',0,100);
      INSERT INTO tenants VALUES ('t1','原组织',100);
      INSERT INTO memberships VALUES ('u1','t1','member');
      INSERT INTO users VALUES ('u2','old-colleague','second-hash',0,100);
      INSERT INTO memberships VALUES ('u2','t1','member');
      INSERT INTO tenants VALUES ('t2','另一个组织',90);
      INSERT INTO memberships VALUES ('u1','t2','member');
      INSERT INTO sessions VALUES ('existing-token','u1','t1',2000,100);
      PRAGMA user_version = 2;
    `)
    db.close()
    store = await SqliteStore.open(filename)
    assert.equal(store.db.prepare('PRAGMA user_version').get().user_version, 12)
    assert.equal((await store.findUser('old-user', 't1')).passwordHash, 'existing-hash')
    assert.equal((await store.getSession('existing-token', 1000)).principal.role, 'user')
    assert.equal((await store.accessSnapshot(await store.getPrincipal('u1', 't1'))).legacyRuntime, true)
    assert.equal((await store.accessSnapshot(await store.getPrincipal('u2', 't1'))).legacyRuntime, true)
    assert.equal((await store.accessSnapshot(await store.getPrincipal('u1', 't2'))).legacyRuntime, false)
    assert.equal((await store.getPrincipal('u1')).tenantId, 't1', 'login preserves the legacy tenant associated with native history')
    assert.equal(await store.getSuperAdmin(), undefined)
    assert.equal(await bootstrapAdmin(store, { password }), true)
    assert.equal((await store.listUsers()).total, 3)
  } finally { await store?.close(); await rm(root, { recursive: true, force: true }) }
})

test('native dsh web fails closed when no initial admin password is configured', { timeout: 45000 }, async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-admin-required-'))
  try { await assert.rejects(startApp(root), /GOOCI_ADMIN_PASSWORD/) }
  finally { await rm(root, { recursive: true, force: true }) }
})
