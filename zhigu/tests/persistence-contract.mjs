import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { requireStore, StoreConflict, StoreProtected } from '../libs/gooci-dsh-storage/index.mjs'

/** Reusable provider contract: a PostgreSQL adapter can run these same assertions. */
export async function persistenceContract(open) {
  const store = requireStore(await open())
  try {
    const tenant = { id: randomUUID(), name: '同一组织', createdAt: Date.now() }
    const seed = name => {
      const user = { id: randomUUID(), username: name, passwordHash: 'test-only-hash', disabled: false, createdAt: Date.now() }
      return { tenant, user }
    }
    const alice = seed('alice'), bob = seed('bob')
    await store.createAccount(alice); await store.createAccount(bob)
    const a = await store.getPrincipal(alice.user.id), b = await store.getPrincipal(bob.user.id)
    assert.equal(a.tenantId, b.tenantId)
    assert.notEqual(a.userId, b.userId)
    const duplicate = seed('alice')
    await assert.rejects(store.createAccount(duplicate), StoreConflict)
    assert.equal(await store.getPrincipal(duplicate.user.id), undefined)
    await store.putSession({ tokenHash: 'opaque-hash', userId: a.userId, tenantId: a.tenantId, expiresAt: 2000, createdAt: 1000 })
    assert.equal((await store.getSession('opaque-hash', 1999)).principal.userId, a.userId)
    assert.equal(await store.getSession('opaque-hash', 2000), undefined)
    await store.deleteSession('opaque-hash')
    assert.equal(await store.getSession('opaque-hash', 1000), undefined)
    assert.equal(await store.consumeLoginAttempt('attempt', 1000, 100, 2), true)
    assert.equal(await store.consumeLoginAttempt('attempt', 1010, 100, 2), true)
    assert.equal(await store.consumeLoginAttempt('attempt', 1020, 100, 2), false)
    assert.equal(await store.consumeLoginAttempt('attempt', 1100, 100, 2), true)
    const admin = seed('admin')
    assert.equal(await store.bootstrapAdmin(admin), true)
    assert.equal(await store.bootstrapAdmin(seed('other-admin')), false)
    assert.equal((await store.getSuperAdmin()).id, admin.user.id)
    assert.equal((await store.getPrincipal(admin.user.id)).role, 'superadmin')
    assert.equal(await store.findUser('other-admin'), undefined)
    await assert.rejects(store.createAccount({ ...seed('escalated'), user: { ...seed('escalated').user, role: 'superadmin' } }), StoreProtected)
    await assert.rejects(store.updateUser(admin.user.id, { disabled: true }), StoreProtected)
    await assert.rejects(store.updateUser(admin.user.id, { passwordHash: 'replacement' }), StoreProtected)
    const users = await store.listUsers(0, 50)
    assert.equal(users.total, 3)
    assert.ok(users.items.every(user => !('passwordHash' in user)))
    await store.putSession({ tokenHash: 'bob-token', userId: b.userId, tenantId: b.tenantId, expiresAt: 2000, createdAt: 1000 })
    const disabled = await store.updateUser(b.userId, { disabled: true })
    assert.deepEqual(disabled.revokedTokenHashes, ['bob-token'])
    assert.equal(await store.getPrincipal(b.userId), undefined)
    assert.equal(await store.getSession('bob-token', 1000), undefined)
    await store.updateUser(b.userId, { disabled: false })
    assert.equal((await store.getPrincipal(b.userId)).role, 'user')
    await store.updateUser(b.userId, { passwordHash: 'new-password-hash' })
    assert.equal((await store.findUser('bob', tenant.id)).passwordHash, 'new-password-hash')
    assert.equal(await store.findUser('bob'), undefined, 'Tenant accounts never resolve without a tenant')
    assert.equal(await store.changePassword(admin.user.id, 'wrong', 'next'), undefined)
    assert.ok(await store.changePassword(admin.user.id, admin.user.passwordHash, 'next'))
    assert.equal((await store.getSuperAdmin()).passwordHash, 'next')
    return alice
  } finally { await store.close() }
}
