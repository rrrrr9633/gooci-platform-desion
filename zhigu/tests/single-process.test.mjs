import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, writeFile, rm, symlink } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { eventually, rpc, success, follow, fixture } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'

function images(value, result = new Map()) {
  if (!value || typeof value !== 'object') return result
  if (value.type === 'image' && value.attachment) result.set(value.attachment.attachmentId, value.attachment)
  for (const item of Object.values(value)) images(item, result)
  return result
}

async function children(pid) {
  const { stdout } = await promisify(execFile)('ps', ['-axo', 'pid=,ppid=,comm='])
  const rows = stdout.trim().split('\n').map(line => { const [, id, parent, name] = line.match(/^\s*(\d+)\s+(\d+)\s+(.*)$/); return { id: Number(id), parent: Number(parent), name } })
  const ids = new Set([pid]), found = []
  for (;;) {
    const next = rows.filter(row => ids.has(row.parent) && !ids.has(row.id))
    if (!next.length) return found
    next.forEach(row => { ids.add(row.id); found.push(row) })
  }
}

test('legacy data remains isolated after migrating to one DSH process under concurrent traffic', { timeout: 120000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-single-migration-'))
  const password = 'single-process-fixture-password'
  const model = await fixture()
  let app
  const streams = []
  try {
    const legacy = join(home, 'legacy.patch.yml')
    await writeFile(legacy, '- id: gooci-multi-tenant\n  config:\n    runtimeMode: process\n')
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password }, ['--patch', legacy])
    let admin = client(app)
    const adminId = (await admin.request('/auth/login', 'POST', { username: 'admin', password })).body.user.userId
    const accounts = []
    for (const username of ['alice', 'bob']) {
      const account = (await admin.request('/admin/api/users', 'POST', { username, password })).body.user
      const user = client(app)
      assert.equal((await user.request('/auth/login', 'POST', { username, password, tenantId: account.tenantId })).status, 200)
      accounts.push({ ...account, user, label: 'USER_' + username.toUpperCase() })
    }
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_MIGRATED_ADMIN_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', inputModalities: ['text', 'image'], maxTokens: 128 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const sharp = createRequire(join(harnessRoot, 'packages/attachment/attachment-local/package.json'))('sharp')
    const sharedId = 'session-same-id-across-users'
    for (const [index, account] of accounts.entries()) {
      account.workspace = success(await rpc(account.user, 'workspace/initializeDefault')).workspace
      account.sessionId = success(await rpc(account.user, 'session/create', { request: { workspaceId: account.workspace.workspaceId, sessionId: sharedId, agentPreset: 'minimal' } })).sessionId
      account.secretFile = join(account.workspace.path, 'private.txt')
      await writeFile(account.secretFile, account.label + '_FILE')
      const data = await sharp({ create: { width: 3, height: 3, channels: 4, background: index ? '#00ff00' : '#ff0000' } }).png().toBuffer()
      account.stream = await follow(app, account.user, account.sessionId); streams.push(account.stream)
      success(await rpc(account.user, 'session/prompt', { request: { sessionId: account.sessionId, requestId: randomUUID(), mode: 'queue', content: [
        { type: 'text', text: account.label + '_LEGACY' }, { type: 'image', mediaType: 'image/png', data: data.toString('base64') },
      ] } }))
      await eventually(() => JSON.stringify(account.stream.frames).includes('REPLY_' + account.label + '_LEGACY'))
      account.attachmentId = [...images(account.stream.frames).keys()][0]
      assert.ok(account.attachmentId)
      account.image = success(await rpc(account.user, 'session/attachment', { request: { sessionId: sharedId, attachmentId: account.attachmentId } })).data
    }
    const credentialFile = join(home, 'gooci/users', adminId, 'dsh/.credentials.yaml')
    const credentialsBefore = await readFile(credentialFile, 'utf8')
    accounts.forEach(account => account.stream.socket.terminate())
    const cookies = [admin.cookie, ...accounts.map(account => account.user.cookie)]
    await app.close()
    app = await startApp(home)
    admin = client(app, cookies[0])
    accounts.forEach((account, index) => { account.user = client(app, cookies[index + 1]) })

    await t.test('existing identities, native histories, workspaces, attachments and administrator configuration survive', async () => {
      for (const account of accounts) {
        assert.equal((await account.user.request('/auth/me')).body.user.userId, account.userId)
        assert.equal(success(await rpc(account.user, 'workspace/initializeDefault')).workspace.workspaceId, account.workspace.workspaceId)
        account.stream = await follow(app, account.user, sharedId); streams.push(account.stream)
        assert.match(JSON.stringify(account.stream.frames), new RegExp(account.label + '_LEGACY'))
        assert.equal(success(await rpc(account.user, 'session/attachment', { request: { sessionId: sharedId, attachmentId: account.attachmentId } })).data, account.image)
        assert.equal(await readFile(account.secretFile, 'utf8'), account.label + '_FILE')
      }
      assert.equal(await readFile(credentialFile, 'utf8'), credentialsBefore)
      assert.equal(success(await rpc(accounts[0].user, 'session/modelCatalog')).default.model, 'fixture')
      assert.equal((await children(app.pid)).filter(row => /node|dsh/i.test(row.name)).length, 0)
    })

    await t.test('simultaneous streams, identical session IDs and native event feeds do not cross users', async () => {
      for (const account of accounts) {
        account.eventId = randomUUID()
        account.stream.socket.send(JSON.stringify({ type: 'open', streamId: account.eventId, endpoint: '$events', payload: { args: {} } }))
      }
      await eventually(() => accounts.every(account => account.stream.frames.some(frame => frame.streamId === account.eventId && frame.type === 'item')))
      await Promise.all(accounts.map(async account => {
        success(await rpc(account.user, 'workspace/rename', { request: { workspaceId: account.workspace.workspaceId, title: account.label + '_WORKSPACE' } }))
        success(await rpc(account.user, 'session/rename', { request: { sessionId: sharedId, title: account.label + '_SESSION' } }))
        for (let index = 0; index < 6; index++) {
          const label = account.label + '_PARALLEL_' + index
          const content = [{ type: 'text', text: label }]
          if (index === 0) content.push({ type: 'image', mediaType: 'image/png', data: account.image })
          success(await rpc(account.user, 'session/prompt', { request: { sessionId: sharedId, requestId: randomUUID(), mode: 'queue', content } }))
          await eventually(() => JSON.stringify(account.stream.frames).includes('REPLY_' + label))
        }
      }))
      for (const [index, account] of accounts.entries()) {
        assert.doesNotMatch(JSON.stringify(account.stream.frames), new RegExp(accounts[1 - index].label))
        const reads = await Promise.all(Array.from({ length: 15 }, () => rpc(account.user, 'session/list', { _request: {} })))
        for (const result of reads) assert.doesNotMatch(JSON.stringify(success(result)), new RegExp(accounts[1 - index].label))
        for (const call of model.calls.filter(call => JSON.stringify(call.body).includes(account.label))) {
          assert.doesNotMatch(JSON.stringify(call.body), new RegExp(accounts[1 - index].label))
          const requestImages = call.body.messages.flatMap(message => message.content ?? []).filter(block => block.type === 'image' && block.source?.data)
          for (const image of requestImages) {
            const pixel = await sharp(Buffer.from(image.source.data, 'base64')).raw().toBuffer()
            assert.equal(pixel[index], 255, 'The shared model received another user image')
          }
        }
      }
      assert.equal((await children(app.pid)).filter(row => /node|dsh/i.test(row.name)).length, 0)
    })

    await t.test('direct file URLs, symlinks, foreign attachment IDs and upload targets are denied', async () => {
      const [alice, bob] = accounts
      assert.equal((await alice.user.request('/api/file?path=' + encodeURIComponent(alice.secretFile))).text, alice.label + '_FILE')
      for (const method of ['GET', 'HEAD']) {
        const response = await bob.user.request('/api/file?path=' + encodeURIComponent(alice.secretFile), method)
        assert.equal(response.status, 404); assert.doesNotMatch(response.text, /USER_ALICE/)
      }
      const link = join(bob.workspace.path, 'foreign.txt')
      await symlink(alice.secretFile, link)
      assert.equal((await bob.user.request('/api/file?path=' + encodeURIComponent(link))).status, 403)
      assert.equal((await bob.user.request('/api/file?path=' + encodeURIComponent(credentialFile))).status, 404)
      assert.equal((await rpc(bob.user, 'session/attachment', { request: { sessionId: sharedId, attachmentId: alice.attachmentId } })).ok, false)
      const unique = success(await rpc(alice.user, 'session/create', { request: { workspaceId: alice.workspace.workspaceId, agentPreset: 'minimal' } })).sessionId
      const upload = await fetch(app.url + '/api/session/uploadFileBinary?sessionId=' + encodeURIComponent(unique) + '&name=foreign.txt', {
        method: 'POST', headers: { cookie: bob.user.cookie, origin: app.url, 'content-type': 'application/octet-stream' }, body: 'FOREIGN_UPLOAD',
      })
      assert.equal((await upload.json()).ok, false)
      assert.equal((await rpc(bob.user, 'session/cancel', { request: { sessionId: unique } })).ok, false)
      assert.equal((await rpc(bob.user, 'workspace/delete', { request: { workspaceId: alice.workspace.workspaceId } })).ok, false)
    })

    await t.test('logout and relogin retain ownership without restarting DSH or affecting the other user', async () => {
      const [alice, bob] = accounts
      const pid = app.pid
      const oldCookie = alice.user.cookie
      assert.equal((await alice.user.request('/auth/logout', 'POST')).status, 200)
      await eventually(() => alice.stream.socket.readyState === 3)
      assert.equal(bob.stream.socket.readyState, 1)
      assert.equal((await client(app, oldCookie).request('/api/file?path=' + encodeURIComponent(alice.secretFile))).status, 401)
      assert.equal((await alice.user.request('/auth/login', 'POST', { username: 'alice', password, tenantId: alice.tenantId })).status, 200)
      assert.equal(success(await rpc(alice.user, 'workspace/initializeDefault')).workspace.workspaceId, alice.workspace.workspaceId)
      assert.equal(app.pid, pid)
      assert.equal((await children(app.pid)).filter(row => /node|dsh/i.test(row.name)).length, 0)
    })

    await t.test('the default native agent reads only its workspace instructions', async () => {
      await Promise.all(accounts.map(async account => {
        await writeFile(join(account.workspace.path, 'AGENTS.md'), account.label + '_INSTRUCTIONS')
        const id = success(await rpc(account.user, 'session/create', { request: { workspaceId: account.workspace.workspaceId } })).sessionId
        const stream = await follow(app, account.user, id); streams.push(stream)
        const label = account.label + '_STANDARD'
        success(await rpc(account.user, 'session/prompt', { request: { sessionId: id, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: label }] } }))
        try { await eventually(() => JSON.stringify(stream.frames).includes('REPLY_' + label)) }
        catch (error) { throw new Error(JSON.stringify(stream.frames) + '\n' + account.user.diagnostics(), { cause: error }) }
        const request = model.calls.find(call => JSON.stringify(call.body).includes(label))
        assert.match(JSON.stringify(request.body), new RegExp(account.label + '_INSTRUCTIONS'))
        assert.doesNotMatch(JSON.stringify(request.body), new RegExp(accounts.find(other => other !== account).label))
      }))
    })

    await t.test('remote settings cannot inject executable configuration or change runtime providers', async () => {
      assert.equal((await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: { __jsExpr: 'process.env' } } })).ok, false)
      assert.equal((await rpc(admin, 'settings/update', { ns: 'gooci-user-webserver', patch: { port: 9999 } })).ok, false)
      assert.equal((await rpc(accounts[0].user, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'unapproved' } })).ok, false)
      assert.equal(success(await rpc(accounts[0].user, 'session/modelCatalog')).default.model, 'fixture')
    })
  } finally {
    streams.forEach(stream => stream.socket.terminate())
    await app?.close(); await model.close(); await rm(home, { recursive: true, force: true })
  }
})
