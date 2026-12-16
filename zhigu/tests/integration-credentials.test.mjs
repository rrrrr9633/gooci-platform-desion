import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { join } from 'node:path'
import { setup, command } from './integration-fixtures.mjs'
import { startApp, client } from './helpers.mjs'

test('integration credentials: manual IDs are required and unique globally; secrets are encrypted and admin-only', { timeout: 90000 }, async () => {
  const f = await setup(), db = new DatabaseSync(join(f.home, 'gooci/gooci.sqlite'))
  const reveal = actor => actor.request('/gooci/integrations/secret', 'POST', { clientId: f.integration.clientId })
  try {
    assert.equal(f.integration.clientId, 'aios-demo1')
    for (const clientId of [undefined, '', '../escape', 'a/b', 'a:b', 'a b', '-prefix', 'a'.repeat(129)]) {
      assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, create: true, clientId })).status, 400)
    }
    for (const clientId of ['aios-demo1', 'AIOS-DEMO1']) {
      const duplicate = await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, create: true, clientId })
      assert.equal(duplicate.status, 409); assert.equal(duplicate.body.error, 'CLIENT_ID_EXISTS')
    }
    const other = (await command(f.admin, 'tenant.create', { name: '其他租户' })).tenantId
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, create: true, tenantId: other, defaultRoles: [], solutions: [] })).status, 409)
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, tenantId: other })).status, 404)
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, clientId: 'unknown' })).status, 404)
    const record = db.prepare('SELECT * FROM integration_clients WHERE id=?').get(f.integration.clientId)
    assert.ok(record.secret_encrypted); assert.equal(JSON.stringify(record).includes(f.integration.clientSecret), false)
    assert.equal((await reveal(f.guest)).status, 401)
    const session = await f.exchange(await f.ticket()), member = f.bearer(session.body.access_token)
    assert.equal((await reveal(member)).status, 403)
    await command(f.admin, 'member.create', { tenantId: f.tenantId, username: 'manager', password: 'tenant-manager-password', roles: [f.tenantId + ':admin'] })
    const manager = client(f.app)
    assert.equal((await manager.request('/auth/login', 'POST', { tenantId: f.tenantId, username: 'manager', password: 'tenant-manager-password' })).status, 200)
    assert.equal((await reveal(manager)).status, 403)
    const shown = await reveal(f.admin)
    assert.equal(shown.status, 200); assert.equal(shown.body.clientSecret, f.integration.clientSecret)
    assert.match(shown.headers.get('cache-control'), /no-store/)
    assert.equal((await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, name: '改名' })).status, 200)
    assert.equal((await reveal(f.admin)).body.clientSecret, f.integration.clientSecret)
    const active = await f.exchange(await f.ticket())
    await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, disabled: true })
    assert.equal((await f.ticket()).status, 403)
    assert.equal((await f.bearer(active.body.access_token).request('/auth/me')).status, 401)
    assert.equal((await reveal(f.admin)).body.clientSecret, f.integration.clientSecret, 'Disabled secrets remain visible to the superadmin')
    const rotated = await f.admin.request('/gooci/integrations', 'POST', { ...f.payload, disabled: true, rotateSecret: true })
    assert.equal(rotated.status, 200); assert.notEqual(rotated.body.clientSecret, f.integration.clientSecret)
    assert.equal((await reveal(f.admin)).body.clientSecret, rotated.body.clientSecret)
    await f.admin.request('/gooci/integrations', 'POST', f.payload)
    assert.equal((await f.ticket()).status, 401, 'Re-enabling never restores the old secret')
    const listed = await f.admin.request('/gooci/integrations?tenantId=' + f.tenantId)
    assert.equal(Object.hasOwn(listed.body.items[0], 'clientSecret'), false)
    assert.equal(listed.text.includes(rotated.body.clientSecret), false)
    const audits = db.prepare("SELECT * FROM audit_logs WHERE action='integration.secret.viewed'").all()
    assert.ok(audits.length >= 4); assert.equal(JSON.stringify(audits).includes(rotated.body.clientSecret), false)
  } finally { db.close(); await f.close() }
})

test('integration credentials: required encrypted keys and identities survive restart', { timeout: 90000 }, async () => {
  const f = await setup(); let restarted
  try {
    const session = await f.exchange(await f.ticket())
    const db = new DatabaseSync(join(f.home, 'gooci/gooci.sqlite'))
    try {
      assert.equal(db.prepare('PRAGMA user_version').get().user_version, 12)
      assert.throws(() => db.prepare('UPDATE integration_clients SET secret_encrypted=NULL').run(), /NOT NULL/)
    } finally { db.close() }
    await f.app.close()
    restarted = await startApp(f.home, { GOOCI_ADMIN_PASSWORD: 'integration-test-password' })
    const admin = client(restarted), guest = client(restarted)
    await admin.request('/auth/login', 'POST', { username: 'admin', password: 'integration-test-password' })
    assert.equal((await admin.request('/gooci/integrations/secret', 'POST', { clientId: f.integration.clientId })).body.clientSecret, f.integration.clientSecret)
    assert.equal((await guest.request('/auth/me', 'GET', undefined, { headers: { authorization: 'Bearer ' + session.body.access_token } })).body.user.userId, session.body.user.userId)
    assert.equal((await guest.request('/openapi/v1/sessions/revoke', 'POST', { subject: 'unused' }, { headers: f.serviceHeaders })).status, 200)
  } finally { await restarted?.close(); await f.close() }
})
