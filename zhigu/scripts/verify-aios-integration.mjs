/** Optional live acceptance: uses the configured model and creates one identity-check conversation. */
import assert from 'node:assert/strict'
import { randomBytes, createHash, randomUUID } from 'node:crypto'
import WebSocket from 'ws'

const aios = process.env.AIOS_URL ?? 'http://127.0.0.1:28080'
const parentOrigin = process.env.AIOS_PARENT_ORIGIN ?? 'http://127.0.0.1:5555'
const tenant = process.env.AIOS_TENANT ?? 'ai-demo1', username = process.env.AIOS_USERNAME ?? 'superadmin'
if (!process.env.AIOS_TEST_PASSWORD) throw Error('Set AIOS_TEST_PASSWORD; credentials are never printed')
const api = async (path, method = 'GET', body, token) => {
  const response = await fetch(aios + path, { method, redirect: 'error', signal: AbortSignal.timeout(30000), headers: { 'content-type': 'application/json', ...(token ? { authorization: 'Bearer ' + token } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) })
  const value = await response.json(); assert.equal(value.code, 0, `${path}: ${value.message}`); return value.data
}
const login = await api('/api/auth/login', 'POST', { tenantCode: tenant, username, password: process.env.AIOS_TEST_PASSWORD })
const config = await api('/api/dsh/integration/config?parentOrigin=' + encodeURIComponent(parentOrigin), 'GET', undefined, login.accessToken)
assert.ok(config.clientId && config.platformUrl && !config.clientSecret)
const verifier = randomBytes(32).toString('base64url'), nonce = randomBytes(32).toString('base64url')
const ticket = await api('/api/dsh/integration/ticket', 'POST', { parentOrigin, embedNonce: nonce, codeChallenge: createHash('sha256').update(verifier).digest('base64url') }, login.accessToken)
const dsh = async (path, body, token) => {
  const response = await fetch(config.platformUrl + path, { method: 'POST', redirect: 'error', signal: AbortSignal.timeout(30000), headers: { origin: new URL(config.platformUrl).origin, 'content-type': 'application/json', ...(token ? { authorization: 'Bearer ' + token } : {}) }, body: JSON.stringify(body) })
  const value = await response.json(); assert.equal(response.status, 200, value.message); return value
}
const session = await dsh('/embed-api/v1/session/exchange', { ticket: ticket.ticket, code_verifier: verifier, embed_nonce: nonce })
assert.equal(session.user.role, 'user'); assert.equal(session.user.tenantAdmin, false)
assert.equal(session.user.integration.externalTenant, tenant)
const rpc = async (method, args) => {
  const value = (await dsh('/api/' + method, { type: 'client-request', rpcId: randomUUID(), method, payload: { args } }, session.access_token)).result
  assert.equal(value.ok, true, value.error?.message); return value.value
}
const presets = (await rpc('agentPresets/list', {})).presets
const preset = presets.find(row => row.name.startsWith(process.env.AIOS_PRESET_NAME ?? 'AIOS 身份验证助手'))
assert.ok(preset, 'Publish and grant the AIOS identity preset first')
const workspace = (await rpc('workspace/initializeDefault', {})).workspace
const sessionId = (await rpc('session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: preset.id } })).sessionId
await rpc('session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: '接入验收：请调用 get_current_auth_context 确认我的当前账号和租户，并按实际结果用中文回答。' }] } })
const wsTicket = await dsh('/embed-api/v1/ws-ticket', {}, session.access_token)
const socket = new WebSocket(config.platformUrl.replace(/^http/, 'ws') + '/api/remote.mux?gooci_ws=' + wsTicket.ticket, { origin: new URL(config.platformUrl).origin })
let identity, answered = false
try {
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => { reject(Error('Model/MCP acceptance timed out')); socket.terminate() }, 90000)
    const visit = value => {
      if (Array.isArray(value)) { value.forEach(visit); return }
      if (!value || typeof value !== 'object') return
      if (value.type === 'tool/result' && !value.data?.message?.isError) for (const item of value.data.message.content ?? []) {
        if (item.type !== 'text') continue
        try { const data = JSON.parse(item.text); if (data.username === username && data.userId === session.user.integration.subject && data.tenantId) identity = data } catch {}
      }
      if (value.type === 'assistant/message' && identity && value.data.message.content.some(item => item.type === 'text' && item.text.includes(username))) answered = true
      Object.values(value).forEach(visit)
    }
    socket.on('open', () => socket.send(JSON.stringify({ type: 'open', streamId: randomUUID(), endpoint: 'session/follow', payload: { args: { request: { address: { kind: 'session', sessionId }, assistantStream: true } } } })))
    socket.on('error', error => { clearTimeout(timer); reject(error) })
    socket.on('message', bytes => {
      const frame = JSON.parse(bytes); visit(frame)
      if (identity && answered) { clearTimeout(timer); resolve() }
    })
  })
  console.log(JSON.stringify({ passed: true, created: session.created, dshTenantId: session.user.tenantId, role: session.user.role, preset: preset.name, availablePresets: presets.map(row => row.name), verifiedMcpIdentity: identity, sessionId }, null, 2))
} finally { socket.close() }
// Verify the existing AIOS logout endpoint also revokes the DSH session.
await api('/api/auth/logout', 'POST', {}, login.accessToken)
const afterLogout = await fetch(config.platformUrl + '/auth/me', { headers: { authorization: 'Bearer ' + session.access_token } })
assert.equal(afterLogout.status, 401, 'AIOS logout must revoke embedded DSH access')
console.log('AIOS logout revoked the embedded session.')
