import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, stat } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { persistenceContract } from './persistence-contract.mjs'

test('SQLite fulfills the async provider contract including shared organization membership', async () => {
  await persistenceContract(() => SqliteStore.open(':memory:'))
})
test('SQLite persists data, records migration version, and makes private database files', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-store-'))
  try {
    const filename = join(root, 'db.sqlite')
    const alice = await persistenceContract(() => SqliteStore.open(filename))
    const store = await SqliteStore.open(filename)
    try {
      assert.equal((await store.findUser('alice', alice.tenant.id)).id, alice.user.id)
      assert.equal(store.db.prepare('PRAGMA user_version').get().user_version, 12)
      assert.equal((await stat(filename)).mode & 0o777, 0o600)
      store.db.exec('PRAGMA user_version = 99')
    } finally { await store.close() }
    await assert.rejects(SqliteStore.open(filename), /Unsupported.*schema/)
  } finally { await rm(root, { recursive: true, force: true }) }
})
