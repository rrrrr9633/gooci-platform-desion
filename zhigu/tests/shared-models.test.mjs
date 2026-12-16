import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { mkdtemp, rm, readFile, writeFile, readdir } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { spawnSync } from 'node:child_process'
import { createRequire } from 'node:module'
import WebSocket from 'ws'
import { startApp, client } from './helpers.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'
import { confinedCommand } from '../packages/gooci-dsh-multi-tenant-plugin/src/confinement.mjs'

import { eventually, rpc, success, follow, fixture } from './native-fixtures.mjs'

test('administrator models serve private native sessions without distributing API keys', { timeout: 120000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-shared-models-'))
  const password = 'shared-model-test-password', key = 'FAKE_ADMIN_SHARED_KEY', rotated = 'FAKE_ROTATED_SHARED_KEY'
  const model = await fixture(), model2 = await fixture()
  let app, streamA, streamB
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    let admin = client(app), alice = client(app), bob = client(app)
    const principal = (await admin.request('/auth/login', 'POST', { username: 'admin', password })).body.user
    const a = (await admin.request('/admin/api/users', 'POST', { username: 'alice', password })).body.user
    const b = (await admin.request('/admin/api/users', 'POST', { username: 'bob', password })).body.user
    assert.equal((await alice.request('/auth/login', 'POST', { username: 'alice', password, tenantId: a.tenantId })).status, 200)
    assert.equal((await bob.request('/auth/login', 'POST', { username: 'bob', password, tenantId: b.tenantId })).status, 200)
    const models = [{ id: 'gooci-test', name: '共享模型', inputModalities: ['text', 'image'], maxTokens: 128 }]
    await t.test('native administrator settings configure the shared provider and ordinary users cannot modify it', async () => {
      success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: key }))
      success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models } }))
      success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'gooci-test', reasoningEffort: 'off' } }))
      const html = await alice.request('/')
      assert.equal(html.status, 200, html.text)
      assert.match(html.text, /__GOOCI_MODEL_POLICY__/)
      assert.doesNotMatch(html.text, /@deepseek-ai\/dsh-client-ui-settings-models"/)
      const catalog = success(await rpc(alice, 'session/modelCatalog'))
      assert.equal(catalog.default.model, 'gooci-test')
      assert.ok(catalog.groups.some(group => group.models.some(model => model.id === 'gooci-test')))
      for (const user of [alice, bob]) {
        assert.equal((await rpc(user, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'USER_OVERRIDE' })).ok, false)
        assert.equal((await rpc(user, 'credentials/unset', { ref: 'DEEPSEEK_API_KEY' })).ok, false)
        for (const ns of ['llm-deepseek', 'llm-pi-ai', 'agent-default-model']) {
          assert.equal((await rpc(user, 'settings/update', { ns, patch: { baseURL: model2.url } })).ok, false)
          assert.equal((await rpc(user, 'settings/replace', { ns, section: {} })).ok, false)
          assert.equal((await rpc(user, 'settings/mutate', { ns, ops: [{ op: 'set', path: ['baseURL'], value: model2.url }] })).ok, false)
        }
      }
      const personal = join(home, 'gooci/users', a.userId, 'dsh')
      await writeFile(join(personal, '.credentials.yaml'), 'version: 1\nrefs:\n  DEEPSEEK_API_KEY: USER_OVERRIDE\n', { mode: 0o600 })
      assert.equal(success(await rpc(alice, 'credentials/describe', { refs: ['DEEPSEEK_API_KEY'] })).DEEPSEEK_API_KEY.writable, false)
      assert.doesNotMatch((await alice.request('/gooci/models')).text, new RegExp(key))
      const command = await confinedCommand({ root: join(home, 'gooci/users', a.userId), harnessRoot, pluginRoot, bin: '--input-type=module', args: ['-e', "import{readFileSync}from'node:fs';try{console.log(readFileSync(process.argv[1],'utf8'))}catch(error){console.log(error.code)}", join(home, 'gooci/users', principal.userId, 'dsh/.credentials.yaml')] })
      const probe = spawnSync(command.command, command.args, { encoding: 'utf8' })
      assert.equal(probe.status, 0, probe.stderr)
      assert.match(probe.stdout, /EPERM|EACCES/); assert.doesNotMatch(probe.stdout, new RegExp(key))
    })
    const wsA = success(await rpc(alice, 'workspace/initializeDefault')).workspace
    const wsB = success(await rpc(bob, 'workspace/initializeDefault')).workspace
    const sessionA = success(await rpc(alice, 'session/create', { request: { workspaceId: wsA.workspaceId, agentPreset: 'minimal' } })).sessionId
    const sessionB = success(await rpc(bob, 'session/create', { request: { workspaceId: wsB.workspaceId, agentPreset: 'minimal' } })).sessionId
    const prompt = (user, sessionId, text, extra = []) => rpc(user, 'session/prompt', { request: { requestId: randomUUID(), sessionId, mode: 'queue', content: [{ type: 'text', text }, ...extra] } })
    await t.test('two isolated sessions receive streamed responses using the administrator key', async () => {
      streamA = await follow(app, alice, sessionA); streamB = await follow(app, bob, sessionB)
      success(await prompt(alice, sessionA, 'USER_A'))
      success(await prompt(bob, sessionB, 'USER_B'))
      await eventually(() => JSON.stringify(streamA.frames).includes('REPLY_USER_A') && JSON.stringify(streamB.frames).includes('REPLY_USER_B'))
      assert.doesNotMatch(JSON.stringify(streamB.frames), /USER_A/)
      assert.doesNotMatch(JSON.stringify(streamA.frames), /USER_B|FAKE_ADMIN_SHARED_KEY/)
      assert.ok(model.calls.length >= 2)
      assert.ok(model.calls.every(call => call.key === key))
      assert.equal(success(await rpc(admin, 'session/list', { _request: {} })).items.length, 0)
      assert.equal(success(await rpc(bob, 'session/list', { _request: {} })).items.length, 1)
      assert.notEqual(wsA.workspaceId, wsB.workspaceId)
      for (const user of [a, b]) assert.doesNotMatch(await readFile(join(home, 'gooci/users', user.userId, 'dsh/.transport-credentials.yaml'), 'utf8'), new RegExp(key))
    })
    await t.test('images reach the provider without persisting another user attachment in the administrator home', async () => {
      const sharp = createRequire(join(harnessRoot, 'packages/attachment/attachment-local/package.json'))('sharp')
      const data = await sharp({ create: { width: 2, height: 2, channels: 4, background: { r: 1, g: 2, b: 3, alpha: 1 } } }).png().toBuffer()
      const image = { type: 'image', mediaType: 'image/png', data: data.toString('base64') }
      success(await prompt(alice, sessionA, 'USER_IMAGE', [image]))
      await eventually(() => JSON.stringify(streamA.frames).includes('REPLY_USER_IMAGE'))
      assert.ok(model.calls.some(call => JSON.stringify(call.body).includes('"type":"image"')))
      const temporary = await readdir(join(home, 'gooci/users', principal.userId, 'tmp'))
      assert.ok(temporary.every(name => !name.startsWith('model-images-')))
    })
    await t.test('cancel closes the shared inference stream and provider failures never expose its key', async () => {
      success(await prompt(bob, sessionB, 'CANCEL_CALL'))
      let held
      await eventually(() => { held = model.calls.find(call => JSON.stringify(call.body).includes('CANCEL_CALL')); return held })
      success(await rpc(bob, 'session/cancel', { request: { sessionId: sessionB } }))
      await eventually(() => held.disconnected)
      success(await prompt(bob, sessionB, 'ERROR_CALL'))
      await eventually(() => JSON.stringify(streamB.frames).includes('模型调用失败'))
      assert.doesNotMatch(JSON.stringify(streamB.frames), /FAKE_ADMIN_SHARED_KEY|echoed-secret/)
    })
    await t.test('administrator updates the endpoint, key and default without restarting user runtimes', async () => {
      success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: rotated }))
      models.push({ id: 'gooci-test-2', name: '新增模型', inputModalities: ['text'], maxTokens: 128 })
      success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model2.url, models } }))
      success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { model: 'gooci-test-2' } }))
      await eventually(async () => success(await rpc(alice, 'session/modelCatalog')).default.model === 'gooci-test-2')
      success(await rpc(alice, 'session/selectModel', { request: { sessionId: sessionA, provider: 'deepseek-official', model: 'gooci-test', reasoningEffort: 'off' } }))
      assert.equal(success(await rpc(admin, 'session/modelCatalog')).default.model, 'gooci-test-2')
      success(await prompt(alice, sessionA, 'USER_ROTATED'))
      await eventually(() => JSON.stringify(streamA.frames).includes('REPLY_USER_ROTATED'))
      assert.ok(model2.calls.some(call => call.key === rotated))
      const session = success(await rpc(bob, 'session/create', { request: { workspaceId: wsB.workspaceId, agentPreset: 'minimal' } })).sessionId
      success(await prompt(bob, session, 'USER_DEFAULT'))
      await eventually(() => model2.calls.some(call => call.body.model === 'gooci-test-2'))
    })
    await t.test('disabling an account aborts its already admitted shared model call', async () => {
      const carol = client(app)
      const c = (await admin.request('/admin/api/users', 'POST', { username: 'carol', password })).body.user
      assert.equal((await carol.request('/auth/login', 'POST', { username: 'carol', password, tenantId: c.tenantId })).status, 200)
      const workspace = success(await rpc(carol, 'workspace/initializeDefault')).workspace
      const session = success(await rpc(carol, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'minimal' } })).sessionId
      success(await prompt(carol, session, 'CANCEL_CALL'))
      let held
      await eventually(() => { held = model2.calls.find(call => JSON.stringify(call.body).includes('CANCEL_CALL')); return held })
      assert.equal((await admin.request('/admin/api/users/' + c.userId + '/disabled', 'POST', { disabled: true })).status, 200)
      await eventually(() => held.disconnected)
      assert.equal((await carol.request('/gooci/models')).status, 401)
      assert.equal((await alice.request('/gooci/models')).status, 200)
    })
    await t.test('restart preserves shared configuration and independent session ownership', async () => {
      streamA.socket.close(); streamB.socket.close()
      const cookies = [admin.cookie, alice.cookie, bob.cookie]
      await app.close(); app = await startApp(home)
      ;[admin, alice, bob] = cookies.map(cookie => client(app, cookie))
      assert.equal(success(await rpc(alice, 'session/modelCatalog')).default.model, 'gooci-test-2')
      assert.equal(success(await rpc(alice, 'session/list', { _request: {} })).items.length, 1)
      assert.equal(success(await rpc(admin, 'session/list', { _request: {} })).items.length, 0)
      const credentials = await readFile(join(home, 'gooci/users', principal.userId, 'dsh/.credentials.yaml'), 'utf8')
      assert.match(credentials, new RegExp(rotated))
      assert.equal((await rpc(bob, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'forbidden' })).ok, false)
    })
  } finally {
    streamA?.socket.terminate(); streamB?.socket.terminate()
    await app?.close(); await model.close(); await model2.close(); await rm(home, { recursive: true, force: true })
  }
})
