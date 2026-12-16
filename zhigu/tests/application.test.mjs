import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, readFile, writeFile, symlink, mkdir } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID, createHash } from 'node:crypto'
import { get } from 'node:http'
import { spawnSync } from 'node:child_process'
import { once } from 'node:events'
import WebSocket from 'ws'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { hashPassword } from '../packages/gooci-dsh-auth-plugin/src/password.mjs'
import { confinedCommand } from '../packages/gooci-dsh-multi-tenant-plugin/src/confinement.mjs'
import { ensureDirectories } from '../packages/gooci-dsh-multi-tenant-plugin/src/runtimes.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'
import { startApp, client } from './helpers.mjs'

async function rpc(user, method, request) {
  return rpcArgs(user, method, request === undefined ? {} : { [method === 'session/list' ? '_request' : 'request']: request })
}
async function rpcArgs(user, method, args) {
  const response = await user.request('/api/' + method, 'POST', { type: 'client-request', rpcId: randomUUID(), method, payload: { args } })
  assert.equal(response.status, 200, response.text + '\n' + user.diagnostics())
  return response.body.result
}
function success(result) { assert.equal(result.ok, true, JSON.stringify(result)); return result.value }
async function mux(app, user) {
  const socket = new WebSocket(app.url.replace('http:', 'ws:') + '/api/remote.mux', { headers: { cookie: user.cookie, origin: app.url } })
  const frames = []
  socket.on('message', data => frames.push(JSON.parse(data.toString())))
  await once(socket, 'open', { signal: AbortSignal.timeout(10000) })
  return {
    socket, frames,
    open(endpoint, request) { const streamId = randomUUID(); socket.send(JSON.stringify({ type: 'open', streamId, endpoint, payload: { args: request === undefined ? {} : { request } } })); return streamId },
    async next(streamId) {
      const end = Date.now() + 10000
      while (Date.now() < end) {
        const frame = frames.find(item => item.streamId === streamId)
        if (frame) return frame
        await new Promise(resolve => setTimeout(resolve, 15))
      }
      throw new Error('Native stream did not produce a frame: ' + JSON.stringify(frames))
    },
  }
}

test('native dsh web: installed plugins, original UI/RPC/streams and private user runtimes', { timeout: 120000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-native-'))
  let app, store, streamA, streamB, admin
  const password = 'native-test-long-password'
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    admin = client(app)
    const guest = client(app), alice = client(app), bob = client(app)
    let a, b, workspaceA, workspaceB, sessionA, cookieA, originalWelcome
    await t.test('DSH installs the bundle on its original web profile and protects every carrier', async () => {
      const manifest = JSON.parse(await readFile(join(home, 'profiles/web/package.json'), 'utf8'))
      assert.deepEqual(manifest.dsh.profile.bundles, ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app', '@gooci/dsh-app-bundle'])
      assert.equal((await guest.request('/')).status, 303)
      assert.match((await guest.request('/login')).text, /Gooci AIOS/)
      for (const path of ['/api/session/list', '/api/workspace/initializeDefault', '/plugins', '/index.html', '/admin/users', '/admin/api/users']) assert.equal((await guest.request(path)).status, 401)
      assert.equal((await guest.request('/?token=forged')).status, 303)
      const status = await new Promise((resolve, reject) => get(`${app.url}/login`, { headers: { host: 'evil.example' } }, response => { response.resume(); resolve(response.statusCode) }).on('error', reject))
      assert.equal(status, 403)
      await new Promise((resolve, reject) => {
        const ws = new WebSocket(app.url.replace('http:', 'ws:') + '/api/remote.mux', { headers: { origin: app.url } })
        ws.on('open', () => { ws.close(); reject(Error('Anonymous upgrade accepted')) })
        ws.on('unexpected-response', (_req, res) => { assert.equal(res.statusCode, 401); res.resume(); ws.terminate(); resolve() })
        ws.on('error', () => {})
      })
    })
    await t.test('bootstrap admin provisions users, public registration is closed, native UI stays intact', async () => {
      assert.equal((await alice.request('/auth/register', 'POST', { username: 'alice', password })).status, 403)
      assert.doesNotMatch((await guest.request('/login')).text, /id="register"/)
      const firstAdmin = await admin.request('/auth/login', 'POST', { username: 'admin', password })
      assert.equal(firstAdmin.status, 200, firstAdmin.text)
      assert.equal(firstAdmin.body.user.role, 'superadmin')
      assert.equal((await admin.request('/admin/api/users', 'POST', { username: 'alice', password, role: 'superadmin' })).status, 400)
      const created = await admin.request('/admin/api/users', 'POST', { username: 'Alice', password })
      assert.equal(created.status, 201, created.text); a = created.body.user
      assert.equal(a.role, 'user')
      assert.equal(created.headers.get('set-cookie'), null)
      const first = await alice.request('/auth/login', 'POST', { username: 'alice', password, tenantId: a.tenantId })
      assert.equal(first.status, 200, first.text)
      assert.match(first.headers.get('set-cookie'), /HttpOnly/)
      b = (await admin.request('/admin/api/users', 'POST', { username: 'bob', password })).body.user
      assert.equal((await bob.request('/auth/login', 'POST', { username: 'bob', password, tenantId: b.tenantId })).status, 200)
      for (const path of ['/admin/users', '/admin/api/users']) assert.equal((await alice.request(path)).status, 403)
      assert.equal((await alice.request('/admin/api/users', 'POST', { username: 'injected', password })).status, 403)
      const list = await admin.request('/admin/api/users')
      assert.equal(list.status, 200); assert.equal(list.body.total, 3)
      assert.doesNotMatch(list.text, /passwordHash|scrypt-v1|token_hash/)
      assert.equal((await admin.request('/admin/api/users?offset=invalid')).status, 400)
      const adminId = firstAdmin.body.user.userId
      assert.equal((await admin.request('/admin/api/users/' + adminId + '/disabled', 'POST', { disabled: true })).status, 403)
      assert.equal((await admin.request('/admin/api/users/' + adminId + '/password', 'POST', { password })).status, 403)
      assert.equal((await admin.request('/admin/api/users', 'POST', { username: 'csrf', password }, { headers: { origin: '' } })).status, 403)
      store = await SqliteStore.open(join(home, 'gooci/gooci.sqlite'))
      assert.match((await store.findUser('alice', a.tenantId)).passwordHash, /^scrypt-v1\$/)
      const html = await alice.request('/')
      assert.equal(html.status, 200, html.text)
      assert.match(html.text, /__DSH_BOOT__/)
      assert.match(html.text, /@deepseek-ai\/dsh-client-ui-conversation/)
      assert.match(html.text, /@gooci\/dsh-ui-plugin/)
      assert.doesNotMatch(html.text, /token=/)
      assert.equal(html.headers.get('set-cookie'), null)
      for (const match of html.text.matchAll(/(?:src|href)="([^\"]*plugins\/\?\?[^\"]+)"/g)) {
        const resource = await alice.request('/' + match[1].replace(/^\.?\//, '').replaceAll('&amp;', '&'))
        assert.equal(resource.status, 200, match[1])
        assert.match(resource.headers.get('content-type'), /javascript/)
      }
      const hash = createHash('sha256').update(alice.cookie.split('=')[1]).digest('hex')
      assert.equal((await store.getSession(hash, Date.now())).principal.userId, a.userId)
    })
    await t.test('only administrators can change settings and ordinary profiles stay intact', async () => {
      originalWelcome = success(await rpcArgs(alice, 'settings/describe', {})).namespaces.find(row => row.ns === 'ui-settings-general').value.welcomeNoticeVersion
      assert.equal((await alice.request('/api/settings/mutate', 'POST', { type: 'client-request', rpcId: randomUUID(), method: 'settings/mutate', payload: { args: { ns: 'ui-settings-general', ops: [{ op: 'set', path: ['welcomeNoticeVersion'], value: 'forbidden' }] } } })).status, 403)
      const changed = success(await rpcArgs(admin, 'settings/mutate', { ns: 'ui-settings-general', ops: [{ op: 'set', path: ['welcomeNoticeVersion'], value: '2026-09-28.1' }] }))
      assert.equal(changed.value.welcomeNoticeVersion, '2026-09-28.1')
      const settingsB = success(await rpcArgs(bob, 'settings/describe', {}))
      assert.notEqual(settingsB.namespaces.find(row => row.ns === 'ui-settings-general').value.welcomeNoticeVersion, '2026-09-28.1')
    })
    await t.test('native workspace, session and WebSocket state remain separate for each user', async () => {
      workspaceA = success(await rpc(alice, 'workspace/initializeDefault')).workspace
      workspaceB = success(await rpc(bob, 'workspace/initializeDefault')).workspace
      assert.notEqual(workspaceA.workspaceId, workspaceB.workspaceId)
      assert.ok(workspaceA.path.includes(a.userId)); assert.ok(workspaceB.path.includes(b.userId))
      streamA = await mux(app, alice); streamB = await mux(app, bob)
      const streamIdA = streamA.open('workspace/follow'), streamIdB = streamB.open('workspace/follow')
      const frameA = await streamA.next(streamIdA), frameB = await streamB.next(streamIdB)
      assert.equal(frameA.type, 'item', JSON.stringify(frameA)); assert.equal(frameB.type, 'item', JSON.stringify(frameB))
      assert.deepEqual(frameA.value.value.items.map(w => w.workspaceId), [workspaceA.workspaceId])
      assert.deepEqual(frameB.value.value.items.map(w => w.workspaceId), [workspaceB.workspaceId])
      sessionA = success(await rpc(alice, 'session/create', { workspaceId: workspaceA.workspaceId, agentPreset: 'minimal' })).sessionId
      success(await rpc(alice, 'session/rename', { sessionId: sessionA, title: 'ALICE_PRIVATE_SESSION' }))
      const rowsA = success(await rpc(alice, 'session/list', {})), rowsB = success(await rpc(bob, 'session/list', {}))
      assert.equal(rowsA.items.length, 1); assert.equal(rowsB.items.length, 0)
      assert.match(JSON.stringify(rowsA), /ALICE_PRIVATE_SESSION/)
      assert.equal((await rpc(bob, 'workspace/rename', { workspaceId: workspaceA.workspaceId, title: 'stolen' })).ok, false)
      assert.equal((await rpc(bob, 'session/rename', { sessionId: sessionA, title: 'stolen' })).ok, false)
      assert.equal((await rpc(bob, 'session/create', { workspaceId: workspaceA.workspaceId })).ok, false)
      const denied = streamB.open('session/follow', { sessionId: sessionA })
      assert.equal((await streamB.next(denied)).type, 'error')
      assert.doesNotMatch(JSON.stringify(streamB.frames), /ALICE_PRIVATE_SESSION/)
    })
    await t.test('same-organization members have distinct native workspaces and sessions', async () => {
      const now = Date.now(), id = randomUUID()
      await store.createAccount({ user: { id, username: 'colleague', passwordHash: await hashPassword(password), disabled: false, createdAt: now }, tenant: { id: a.tenantId, name: '同一组织', createdAt: now } })
      const colleague = client(app)
      const login = await colleague.request('/auth/login', 'POST', { username: 'colleague', password, tenantId: a.tenantId })
      assert.equal(login.status, 200); assert.equal(login.body.user.tenantId, a.tenantId)
      const workspace = success(await rpc(colleague, 'workspace/initializeDefault')).workspace
      assert.ok(workspace.path.includes(id)); assert.notEqual(workspace.workspaceId, workspaceA.workspaceId)
      assert.equal(success(await rpc(colleague, 'session/list', {})).items.length, 0)
      assert.equal((await rpc(colleague, 'session/rename', { sessionId: sessionA, title: 'forbidden' })).ok, false)
    })
    await t.test('workspace adoption, session cwd and directory browsing reject foreign paths', async () => {
      assert.equal((await rpc(bob, 'workspace/create', { path: workspaceA.path })).ok, false)
      assert.equal((await rpc(bob, 'workspace/create', { path: harnessRoot })).ok, false)
      assert.equal((await rpc(bob, 'session/create', { cwd: workspaceA.path, agentPreset: 'minimal' })).ok, false)
      assert.equal((await rpc(bob, 'session/create', { cwd: harnessRoot, agentPreset: 'minimal' })).ok, false)
      const listing = success(await rpcArgs(bob, 'directoryPicker/list', {}))
      assert.ok(listing.home.includes(b.userId))
      assert.equal((await rpcArgs(bob, 'directoryPicker/list', { path: workspaceA.path })).ok, false)
      assert.equal((await rpcArgs(bob, 'directoryPicker/createDirectory', { path: workspaceA.path, name: 'forbidden' })).ok, false)
    })
    await t.test('the inherited OS file boundary denies other user files and identity database', async () => {
      const root = join(home, 'gooci/users', b.userId)
      const secret = join(workspaceA.path, 'private.txt'); await writeFile(secret, 'ALICE_FILE_SECRET')
      const own = join(workspaceB.path, 'own.txt'); await writeFile(own, 'BOB_OWN_FILE')
      const command = await confinedCommand({ root, harnessRoot, pluginRoot, bin: '--input-type=module', args: ['-e', `import {readFileSync,writeFileSync} from 'node:fs'; for(const p of process.argv.slice(1,4)){try{console.log(readFileSync(p,'utf8'))}catch(e){console.log(e.code)}};try{process.kill(process.ppid,0);console.log('PARENT_SIGNAL_ALLOWED')}catch(e){console.log('PARENT_SIGNAL_'+e.code)};try{writeFileSync(process.argv[4],'invalid');console.log('MANIFEST_WRITE_ALLOWED')}catch(e){console.log('MANIFEST_WRITE_'+e.code)}`, own, secret, join(home, 'gooci/gooci.sqlite'), join(root, 'dsh/profiles/web/package.json')] })
      const result = spawnSync(command.command, command.args, { cwd: root, encoding: 'utf8' })
      assert.equal(result.status, 0, result.stderr)
      assert.match(result.stdout, /BOB_OWN_FILE/)
      assert.doesNotMatch(result.stdout, /ALICE_FILE_SECRET/)
      assert.equal((result.stdout.match(/^EPERM|^EACCES/gm) ?? []).length, 2, result.stdout)
      assert.match(result.stdout, /PARENT_SIGNAL_EPERM/)
      assert.match(result.stdout, /MANIFEST_WRITE_EPERM/)
      const db = join(root, 'dsh/domains.sqlite')
      assert.ok((await readFile(db)).length > 0)
    })
    await t.test('CSRF is rejected and logout closes the authenticated native WebSocket', async () => {
      assert.equal((await alice.request('/auth/logout', 'POST', undefined, { headers: { origin: '' } })).status, 403)
      const old = bob.cookie
      const closed = once(streamB.socket, 'close', { signal: AbortSignal.timeout(5000) })
      assert.equal((await bob.request('/auth/logout', 'POST')).status, 200)
      await closed
      assert.equal((await client(app, old).request('/api/session/list')).status, 401)
      cookieA = alice.cookie
      streamA.socket.close(); await once(streamA.socket, 'close')
    })
    await t.test('restart restores native workspace, session and SQLite-backed ownership', async () => {
      await app.close(); app = await startApp(home)
      const returning = client(app, cookieA)
      assert.equal((await returning.request('/auth/me')).status, 200)
      const workspace = success(await rpc(returning, 'workspace/initializeDefault')).workspace
      assert.equal(workspace.workspaceId, workspaceA.workspaceId)
      const settings = success(await rpcArgs(returning, 'settings/describe', {}))
      assert.equal(settings.namespaces.find(row => row.ns === 'ui-settings-general').value.welcomeNoticeVersion, originalWelcome)
      assert.match(JSON.stringify(success(await rpc(returning, 'session/list', {}))), /ALICE_PRIVATE_SESSION/)
      const session = await mux(app, returning)
      const closed = once(session.socket, 'close', { signal: AbortSignal.timeout(5000) })
      admin = client(app, admin.cookie)
      assert.equal((await admin.request('/admin/api/users/' + a.userId + '/disabled', 'POST', { disabled: true })).status, 200)
      await closed
      assert.equal((await returning.request('/api/session/list')).status, 401)
    })
    await t.test('login scopes duplicate names by tenant, rate limits failures, rotates tokens and expires streams', async () => {
      const account = client(app)
      const created = await admin.request('/admin/api/users', 'POST', { username: 'carol', password })
      assert.equal(created.status, 201)
      const tenantId = created.body.user.tenantId
      assert.equal((await account.request('/auth/login', 'POST', { username: 'carol', password, tenantId })).status, 200)
      const another = await admin.request('/admin/api/users', 'POST', { username: 'CAROL', password })
      assert.equal(another.status, 201)
      assert.notEqual(another.body.user.tenantId, tenantId)
      const old = account.cookie
      assert.equal((await account.request('/auth/login', 'POST', { username: 'carol', password, tenantId })).status, 200)
      assert.notEqual(account.cookie, old)
      assert.equal((await client(app, old).request('/auth/me')).status, 401)
      for (let i = 0; i < 10; i++) assert.equal((await client(app).request('/auth/login', 'POST', { username: 'missing', password, tenantId })).status, 401)
      assert.equal((await client(app).request('/auth/login', 'POST', { username: 'missing', password, tenantId })).status, 429)
      const stream = await mux(app, account)
      const closed = once(stream.socket, 'close', { signal: AbortSignal.timeout(5000) })
      const hash = createHash('sha256').update(account.cookie.split('=')[1]).digest('hex')
      store.db.prepare('UPDATE sessions SET expires_at = ? WHERE token_hash = ?').run(Date.now() - 1, hash)
      await closed
      assert.equal((await account.request('/auth/me')).status, 401)
    })
    await t.test('administrator can enable users, reset passwords and change own password without restart overwriting it', async () => {
      assert.equal((await admin.request('/admin/api/users/' + a.userId + '/disabled', 'POST', { disabled: false })).status, 200)
      const reenabled = client(app)
      assert.equal((await reenabled.request('/auth/login', 'POST', { username: 'alice', password, tenantId: a.tenantId })).status, 200)
      const ownWorkspace = success(await rpc(reenabled, 'workspace/initializeDefault')).workspace
      assert.equal(ownWorkspace.workspaceId, workspaceA.workspaceId)
      const stream = await mux(app, reenabled)
      const closed = once(stream.socket, 'close', { signal: AbortSignal.timeout(5000) })
      const newPassword = 'reset-user-new-password'
      const changed = await admin.request('/admin/api/users/' + a.userId + '/password', 'POST', { password: newPassword })
      assert.equal(changed.status, 200); assert.doesNotMatch(changed.text, /passwordHash|scrypt-v1/)
      await closed
      assert.equal((await reenabled.request('/auth/me')).status, 401)
      assert.equal((await client(app).request('/auth/login', 'POST', { username: 'alice', password, tenantId: a.tenantId })).status, 401)
      const fresh = client(app)
      assert.equal((await fresh.request('/auth/login', 'POST', { username: 'alice', password: newPassword, tenantId: a.tenantId })).status, 200)
      assert.equal(success(await rpc(fresh, 'workspace/initializeDefault')).workspace.workspaceId, workspaceA.workspaceId)
      const adminPassword = 'changed-admin-long-password'
      assert.equal((await admin.request('/auth/password', 'POST', { currentPassword: 'wrong-admin-password', password: adminPassword })).status, 403)
      assert.equal((await admin.request('/auth/password', 'POST', { currentPassword: password, password: adminPassword })).status, 200)
      assert.equal((await admin.request('/auth/me')).status, 401)
      await app.close(); app = await startApp(home, { GOOCI_ADMIN_PASSWORD: 'ignored-new-startup-password' })
      admin = client(app)
      assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 401)
      assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password: 'ignored-new-startup-password' })).status, 401)
      assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password: adminPassword })).status, 200)
      assert.equal((await admin.request('/admin/api/users')).body.items.filter(user => user.role === 'superadmin').length, 1)
    })
  } finally {
    streamA?.socket.terminate(); streamB?.socket.terminate()
    await app?.close(); await store?.close()
    await rm(home, { recursive: true, force: true })
  }
})

test('parent bootstrap refuses a symlink before creating any child directory', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-bootstrap-'))
  try {
    await mkdir(join(root, 'outside'))
    await symlink(join(root, 'outside'), join(root, 'account'))
    await assert.rejects(ensureDirectories(root, ['account', 'profiles']), /symbolic link/)
    await assert.rejects(readFile(join(root, 'outside/profiles')), { code: 'ENOENT' })
  } finally { await rm(root, { recursive: true, force: true }) }
})
