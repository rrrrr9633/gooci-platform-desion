import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { AuthService } from './src/service.mjs'

// Isolated Node test process. No listeners, browser profiles, runtime store or live requests.
const source = 'https://work.example.test'
const target = 'https://zhigu.example.test'
const deploymentId = '00000000-0000-4000-8000-000000000001'
const binding = { enterpriseId: 'company', tenantId: 'tenant', employeeId: 'employee', userId: 'member' }
const launchSource = await readFile(new URL('../../../gooci/frontend/src/api/moduleLaunch.js', import.meta.url), 'utf8')
const script = launchSource.replace(/^import .*$/gm, '').replace(/^export /gm, '')

async function simulate(t, opts = {}) {
  const calls = [], writes = [], locations = []
  const appCode = opts.app ?? 'AI_ZHIGU'
  const workbench = runInNewContext(`${script}\nopenWorkbenchApp`, {
    URL, window: { location: { replace: url => locations.push(new URL(url)) } },
    http: { async post(path, body) {
      calls.push([path, body?.appCode])
      if (opts.noIssue) throw new Error('not configured')
      return { publicOrigin: body?.appCode === 'AI_HUB' ? 'https://classic.example.test' : target, code: 'x'.repeat(43) }
    } }
  })
  const opened = await workbench({ appCode, publicUrl: 'https://unused.example.test' }, true)
  if (!opened || appCode === 'AI_HUB') return { opened, calls, locations }
  assert.equal(locations.length, 1)
  const [url] = locations
  assert.equal(url.origin, target)
  assert.equal(url.pathname, '/gooci/enter')
  assert.deepEqual([...url.searchParams.keys()], ['code'])
  assert.deepEqual(calls, [['/cloud-launch/issue', 'AI_ZHIGU']])
  Object.assign(process.env, {
    GOOCI_ZHIGU_WORKBENCH_ORIGIN: source, GOOCI_ZHIGU_PUBLIC_ORIGIN: target,
    GOOCI_ZHIGU_ENTERPRISE_ID: binding.enterpriseId, GOOCI_ZHIGU_TENANT_ID: binding.tenantId,
    GOOCI_ZHIGU_DEPLOYMENT_ID: opts.noConfig ? '' : deploymentId,
    GOOCI_ZHIGU_DEPLOYMENT_CREDENTIAL: 'synthetic-only',
    GOOCI_ZHIGU_EMPLOYEE_BINDINGS: JSON.stringify([binding])
  })
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    const op = url.split('/').at(-1)
    assert.equal(url, `${source}/api/cloud-launch/${op}`)
    assert.equal(init.redirect, 'error')
    assert.equal(init.credentials, 'omit')
    const body = JSON.parse(init.body)
    assert.equal(body.deploymentId, deploymentId)
    if (op === 'access') assert.equal(body.userId, 'employee')
    calls.push([op])
    const data = { userId: opts.employee ?? 'employee', enterpriseId: opts.enterprise ?? 'company',
      deploymentId: opts.deployment ?? deploymentId, modules: ['AI_ZHIGU'] }
    if (op === 'redeem') data.appCode = opts.issued ?? appCode
    return { status: op === opts.deny ? 403 : 200, json: async () => ({ code: 0, data }) }
  })
  const store = {
    async getPrincipal(userId, tenantId) {
      if (opts.disabled) return
      return { userId, tenantId: opts.tenant ?? tenantId, role: 'user' }
    },
    async listTenants() { return [{ tenantId: 'tenant' }] },
    async deleteExpiredSessions() {},
    async putSession({ userId, tenantId }) { writes.push([userId, tenantId]) }
  }
  const auth = Object.assign(Object.create(AuthService.prototype), {
    config: { sessionTtlMs: 60000 }, origin: target, cookieName: 'test-only', logger: console, store, assets: new Map()
  })
  const response = { setHeader() {}, writeHead(status) { this.status = status }, end() {} }
  await auth.dispatch({ method: 'GET', url: url.pathname + url.search, headers: {
    host: url.host, referer: opts.from ?? source, 'sec-fetch-mode': 'navigate', 'sec-fetch-dest': 'document'
  } }, response, () => assert.fail('unexpected fallback'))
  return { status: response.status, writes, calls }
}

test('classic uses original actor and issue path', async t => {
  const result = await simulate(t, { app: 'AI_HUB' })
  assert.deepEqual(result.calls, [['/console/ai/enter', undefined], ['/cloud-launch/issue', 'AI_HUB']])
  assert.equal(result.locations[0].origin, 'https://classic.example.test')
})
test('Zhigu never falls back to public URL', async t => {
  const result = await simulate(t, { noIssue: true })
  assert.equal(result.opened, false)
  assert.deepEqual(result.locations, [])
})
test('workbench → auth dispatch → bound employee and tenant', async t => {
  const result = await simulate(t)
  assert.deepEqual(result.calls.slice(1), [['redeem'], ['access']])
  assert.deepEqual(result.writes, [['member', 'tenant']])
  assert.equal(result.status, 303)
})
for (const opts of [{ noConfig: true }, { from: 'https://wrong.example.test' }, { deny: 'redeem' },
  { deny: 'access' }, { issued: 'AI_HUB' }, { deployment: 'other' }, { employee: 'unbound' },
  { enterprise: 'other' }, { tenant: 'other' }, { disabled: true }]) {
  test(`fail closed ${JSON.stringify(opts)}`, async t => {
    const result = await simulate(t, opts)
    assert.deepEqual(result.writes, [])
    assert.equal(result.status, opts.noConfig ? 503 : 403)
  })
}
