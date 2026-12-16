import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomBytes, createHash } from 'node:crypto'
import { startApp, client } from './helpers.mjs'

export const random = () => randomBytes(32).toString('base64url')
export const challenge = value => createHash('sha256').update(value).digest('base64url')
export const command = async (admin, name, body) => { const r = await admin.request('/gooci/rbac/commands/' + name, 'POST', body); assert.equal(r.status, 200, r.text); return r.body }
export async function setup(origin = 'http://127.0.0.1:5555') {
  const home = await mkdtemp(join(tmpdir(), 'gooci-integration-'))
  const app = await startApp(home, { GOOCI_ADMIN_PASSWORD: 'integration-test-password' })
  const admin = client(app)
  assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password: 'integration-test-password' })).status, 200)
  const tenantId = (await command(admin, 'tenant.create', { name: 'ai-demo' })).tenantId
  await command(admin, 'tenant.grants', { tenantId, resources: ['preset:standard'] })
  const solution = await command(admin, 'solution.publish', { tenantId, name: '对话助手', preset: 'preset:standard', tools: [], mcps: [] })
  await command(admin, 'tenant.solutions', { tenantId, solutions: [solution.id], includeDependencies: true })
  await command(admin, 'role.permissions', { tenantId, roleId: tenantId + ':member', solutions: [solution.id] })
  const payload = { clientId: 'aios-demo1', tenantId, name: 'AIOS', identitySource: 'aios', externalTenant: 'ai-demo1', origins: [origin], defaultRoles: [tenantId + ':member'], solutions: [solution.id], autoProvision: true, disabled: false }
  const saved = await admin.request('/gooci/integrations', 'POST', { ...payload, create: true })
  assert.equal(saved.status, 200, saved.text)
  const integration = saved.body
  const serviceHeaders = { authorization: 'Basic ' + Buffer.from(integration.clientId + ':' + integration.clientSecret).toString('base64') }
  const guest = client(app)
  const ticket = async (user = { subject: 'user-1', login_name: 'superadmin', display_name: 'AIOS 管理员' }, overrides = {}) => {
    const verifier = random(), nonce = random()
    const response = await guest.request('/openapi/v1/embed/tickets', 'POST', { user, external_tenant: 'ai-demo1', parent_origin: origin, external_session_id: 'upstream-1', embed_nonce: nonce, code_challenge: challenge(verifier), code_challenge_method: 'S256', ...overrides }, { headers: serviceHeaders })
    return { ...response, verifier, nonce }
  }
  const exchange = t => guest.request('/embed-api/v1/session/exchange', 'POST', { ticket: t.body.ticket, code_verifier: t.verifier, embed_nonce: t.nonce })
  const bearer = token => ({ request: (path, method = 'GET', body, options = {}) => guest.request(path, method, body, { headers: { authorization: 'Bearer ' + token, ...options.headers } }), diagnostics: app.stderr })
  return { app, home, admin, tenantId, solution, integration, serviceHeaders, payload, guest, ticket, exchange, bearer, close: async () => { await app.close(); await rm(home, { recursive: true, force: true }) } }
}
