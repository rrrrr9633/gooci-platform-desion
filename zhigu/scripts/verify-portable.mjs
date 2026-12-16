import assert from 'node:assert/strict'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { randomUUID } from 'node:crypto'
import { fixture, rpc, success, follow, eventually } from '../tests/native-fixtures.mjs'

const url = process.env.GOOCI_PUBLIC_ORIGIN
const app = { url }
function client() {
  let cookie = ''
  return {
    get cookie() { return cookie }, diagnostics: () => '',
    async request(path, method = 'GET', body) {
      const response = await fetch(url + path, { method, redirect: 'manual', signal: AbortSignal.timeout(45000),
        headers: { ...(cookie ? { cookie } : {}), ...(!['GET', 'HEAD'].includes(method) ? { origin: url } : {}), ...(body === undefined ? {} : { 'content-type': 'application/json' }) },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }) })
      if (response.headers.get('set-cookie')) cookie = response.headers.get('set-cookie').split(';')[0]
      const text = await response.text()
      return { status: response.status, text, body: response.headers.get('content-type')?.includes('application/json') ? JSON.parse(text) : undefined }
    },
  }
}
const admin = client()
const login = await admin.request('/auth/login', 'POST', { username: 'admin', password: process.env.GOOCI_ADMIN_PASSWORD })
assert.equal(login.status, 200, login.text)
const stateFile = resolve(process.env.GOOCI_PORTABLE_TEST_STATE ?? '.artifacts/portable-test-state.json')
await mkdir(dirname(stateFile), { recursive: true, mode: 0o700 })
if (process.argv.includes('--after-restart')) {
  const state = JSON.parse(await readFile(stateFile, 'utf8'))
  const user = client()
  assert.equal((await user.request('/auth/login', 'POST', { username: state.username, password: state.password, tenantId: state.tenantId })).status, 200)
  const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
  assert.equal(workspace.workspaceId, state.workspaceId)
  const stream = await follow(app, user, state.sessionId)
  try { await eventually(() => JSON.stringify(stream.frames).includes('REPLY_USER_PORTABLE_VALIDATION')) }
  finally { stream.socket.terminate() }
  console.log(JSON.stringify({ ok: true, checks: ['administrator login after restart', 'tenant login after restart', 'workspace persistence', 'conversation persistence'] }))
} else {
  const html = await admin.request('/')
  assert.equal(html.status, 200, html.text.slice(0, 300))
  assert.match(html.text, /__DSH_BOOT__/)
  const assets = [...html.text.matchAll(/(?:src|href)="([^"#]+\.(?:js|css)(?:\?[^\"]*)?)"/g)].map(match => match[1]).filter(path => path.startsWith('/'))
  for (const asset of assets) assert.equal((await admin.request(asset)).status, 200, asset)
  const username = 'portable-' + randomUUID().slice(0, 8), password = randomUUID() + randomUUID()
  const created = await admin.request('/admin/api/users', 'POST', { username, password })
  assert.equal(created.status, 201, created.text)
  const account = created.body.user
  const user = client()
  const userLogin = await user.request('/auth/login', 'POST', { username, password, tenantId: account.tenantId })
  assert.equal(userLogin.status, 200, userLogin.text)
  const model = await fixture()
  let stream
  try {
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'PORTABLE_FAKE_MODEL_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Portable validation fixture', inputModalities: ['text'], maxTokens: 128 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
    const session = success(await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, sessionId: 'portable-' + randomUUID(), agentPreset: 'minimal' } }))
    stream = await follow(app, user, session.sessionId)
    success(await rpc(user, 'session/prompt', { request: { sessionId: session.sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_PORTABLE_VALIDATION' }] } }))
    await eventually(() => JSON.stringify(stream.frames).includes('REPLY_USER_PORTABLE_VALIDATION'), 30000)
    assert.ok(model.calls.length)
    await writeFile(stateFile, JSON.stringify({ username, password, tenantId: account.tenantId, workspaceId: workspace.workspaceId, sessionId: session.sessionId }), { mode: 0o600 })
    console.log(JSON.stringify({ ok: true, checks: ['administrator login', 'native HTML', 'static assets', 'tenant creation and login', 'workspace initialization', 'session creation', 'authenticated WebSocket', 'streaming mock model response'], staticAssets: assets.length }))
  } finally { stream?.socket.terminate(); await model.close() }
}
