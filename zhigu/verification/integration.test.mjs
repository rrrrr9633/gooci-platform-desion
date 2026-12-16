import assert from 'node:assert/strict'
import test from 'node:test'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { mkdir, readFile, readdir, writeFile } from 'node:fs/promises'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import { startModelFixture } from './model-fixture.mjs'
import { startBusinessServer } from './business-server.mjs'

const exec = promisify(execFile)
const project = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const harnessRoot = resolve(project, '../deepseek-harness')
const dshBin = join(harnessRoot, 'apps/cli/lib/bin.js')
const { DeepSeekHarness } = await import(pathToFileURL(join(harnessRoot, 'packages/sdk/client/lib/index.js')))

test('external plugin + real Harness + multi-tenant business API', { timeout: 180_000 }, async t => {
  const artifactRoot = join(project, '.artifacts', new Date().toISOString().replaceAll(':', '-'))
  const templateHome = join(artifactRoot, 'template-home')
  const businessRoot = join(artifactRoot, 'business')
  await mkdir(artifactRoot, { recursive: true })
  const report = { createdAt: new Date().toISOString(), inference: 'local deterministic fixture', harnessVersion: '0.2.1-alpha.2', checks: [], artifactRoot }
  const check = async (name, fn) => t.test(name, async () => {
    try { await fn(); report.checks.push({ name, passed: true }) }
    catch (error) { report.checks.push({ name, passed: false, error: String(error) }); throw error }
  })
  const cliEnv = { PATH: process.env.PATH, DSH_HOME: templateHome, DSH_TELEMETRY_DISABLED: '1' }
  let model, api
  const request = async (path, { token, method = 'GET', body } = {}) => {
    const response = await fetch(`${api.url}${path}`, {
      method, headers: { 'content-type': 'application/json', ...(token ? { authorization: `Bearer ${token}` } : {}) },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      signal: AbortSignal.timeout(35_000),
    })
    return { status: response.status, body: await response.json() }
  }
  const login = async username => {
    const response = await request('/login', { method: 'POST', body: { username, password: `${username}-local-demo` } })
    assert.equal(response.status, 200)
    return response.body.token
  }
  const start = async (token, orderId) => {
    const response = await request('/tasks', { token, method: 'POST', body: { orderId } })
    assert.equal(response.status, 202)
    return response.body.id
  }
  const until = async (predicate, description, timeout = 35_000) => {
    const deadline = Date.now() + timeout
    while (Date.now() < deadline) { const value = await predicate(); if (value) return value; await delay(40) }
    throw new Error(`Timed out: ${description}`)
  }
  const finished = (token, id) => until(async () => {
    const response = await request(`/tasks/${id}`, { token })
    assert.equal(response.status, 200)
    return response.body.finishedAt ? response.body : undefined
  }, `task ${id}`)
  let alice, bob, aliceTask, bobTask, slowTask
  try {
    await check('install external bundle into a named profile through dsh CLI', async () => {
      await exec(process.execPath, [dshBin, '--profile', 'gooci-verify', '--from-default-profile', 'sdk-minimal', '--dump-config'], { env: cliEnv, cwd: project, timeout: 30_000, maxBuffer: 4_000_000 })
      await exec(process.execPath, [dshBin, 'plugin', '--profile', 'gooci-verify', 'add', join(project, 'packages/order-tools'), '--offline', '--config.auto-install-peers=false'], { env: cliEnv, cwd: project, timeout: 30_000, maxBuffer: 4_000_000 })
      const manifest = JSON.parse(await readFile(join(templateHome, 'profiles/gooci-verify/package.json'), 'utf8'))
      assert.ok(manifest.dsh.profile.bundles.includes('@gooci/dsh-order-tools'))
      const dump = await exec(process.execPath, [dshBin, '--profile', 'gooci-verify', '--dump-config'], { env: cliEnv, cwd: project, timeout: 30_000, maxBuffer: 4_000_000 })
      assert.match(dump.stdout, /gooci-order-tools/)
      await writeFile(join(artifactRoot, 'effective-config.yml'), dump.stdout)
    })
    model = await startModelFixture()
    const serverOptions = { root: businessRoot, templateHome, modelUrl: model.url, DeepSeekHarness, dshBin }
    api = await startBusinessServer(serverOptions)
    await check('login rejects invalid credentials; task endpoint requires authentication', async () => {
      assert.equal((await request('/login', { method: 'POST', body: { username: 'alice', password: 'wrong' } })).status, 401)
      assert.equal((await request('/tasks', { method: 'POST', body: { orderId: 'shared-order' } })).status, 401)
      alice = await login('alice'); bob = await login('bob')
      assert.notEqual(alice, bob)
      assert.equal((await request('/tasks', { token: alice, method: 'POST', body: { orderId: 'shared-order', tenantId: 'tenant-b' } })).status, 400)
      assert.equal((await request('/internal/orders/shared-order', { token: alice })).status, 401)
    })
    await check('two tenants invoke the real plugin concurrently and receive only their own order', async () => {
      ;[aliceTask, bobTask] = await Promise.all([start(alice, 'shared-order'), start(bob, 'shared-order')])
      const [a, b] = await Promise.all([finished(alice, aliceTask), finished(bob, bobTask)])
      assert.equal(a.status, 'completed', JSON.stringify(a))
      assert.equal(b.status, 'completed', JSON.stringify(b))
      assert.match(a.result, /ALPHA_ONLY/); assert.doesNotMatch(a.result, /BETA_ONLY/)
      assert.match(b.result, /BETA_ONLY/); assert.doesNotMatch(b.result, /ALPHA_ONLY/)
      for (const record of [a, b]) {
        assert.ok(record.workerClosed)
        assert.ok(record.eventTypes.includes('tool/call'))
        assert.ok(record.eventTypes.includes('tool/result'))
      }
      assert.ok(model.requests.some(record => record.body.messages.some(message => JSON.stringify(message).includes('tenant-b'))))
      for (const record of model.requests) assert.deepEqual(record.toolNames, ['order_lookup'])
      assert.equal(api.audit.filter(row => row.allowed).length, 2)
    })
    await check('cross-tenant result reads and cancellation return 404', async () => {
      assert.equal((await request(`/tasks/${aliceTask}`, { token: bob })).status, 404)
      assert.equal((await request(`/tasks/${bobTask}`, { token: alice })).status, 404)
      assert.equal((await request(`/tasks/${aliceTask}/cancel`, { token: bob, method: 'POST' })).status, 404)
    })
    await check('tool cannot read an order belonging only to the other tenant', async () => {
      const id = await start(alice, 'bob-private')
      const record = await finished(alice, id)
      assert.equal(record.status, 'completed')
      assert.equal(record.result, 'ORDER_UNAVAILABLE')
      assert.doesNotMatch(JSON.stringify(record), /BOB_PRIVATE/)
      assert.ok(api.audit.some(row => row.taskId === id && row.allowed === false))
      const retry = model.requests.find(row => row.orderId === 'bob-private' && JSON.stringify(row.body).includes('tool_result'))
      assert.ok(retry.body.messages.flatMap(message => message.content).some(block => block.type === 'tool_result' && block.is_error))
    })
    await check('model failure becomes a persisted failed task and its worker exits', async () => {
      const id = await start(alice, 'model-failure')
      const record = await finished(alice, id)
      assert.equal(record.status, 'failed')
      assert.equal(record.error.code, 'HARNESS_TURN_FAILED')
      assert.equal(record.workerClosed, true)
      assert.equal(api.running.has(id), false)
    })
    await check('cancellation closes a stalled task runtime without interrupting another tenant', async () => {
      slowTask = await start(alice, 'slow-order')
      await until(() => model.requests.some(row => row.orderId === 'slow-order'), 'stalled model request')
      assert.equal((await request(`/tasks/${slowTask}/cancel`, { token: bob, method: 'POST' })).status, 404)
      const healthy = await start(bob, 'shared-order')
      const [cancelled, completed] = await Promise.all([
        request(`/tasks/${slowTask}/cancel`, { token: alice, method: 'POST' }),
        finished(bob, healthy),
      ])
      assert.equal(cancelled.status, 200)
      assert.equal(cancelled.body.status, 'cancelled')
      assert.equal(cancelled.body.workerClosed, true)
      assert.equal(completed.status, 'completed')
      await until(() => model.requests.find(row => row.orderId === 'slow-order')?.disconnected, 'model connection closed')
    })
    await check('separate runtime homes persist same-named sessions without cross-tenant contents', async () => {
      for (const [id, own, other] of [[aliceTask, 'ALPHA_ONLY', 'BETA_ONLY'], [bobTask, 'BETA_ONLY', 'ALPHA_ONLY']]) {
        const home = join(businessRoot, 'workers', id, 'home')
        const files = await readdir(join(home, 'sessions'), { recursive: true })
        const logs = files.filter(file => file.endsWith('.jsonl'))
        assert.ok(logs.length > 0)
        const text = (await Promise.all(logs.map(file => readFile(join(home, 'sessions', file), 'utf8')))).join('\n')
        assert.match(text, new RegExp(own)); assert.doesNotMatch(text, new RegExp(other))
        assert.match(text, /conversation/)
      }
      assert.equal(api.running.size, 0)
      assert.equal(api.capabilities.size, 0)
    })
    await check('business API restart recovers saved results and preserves tenant ownership', async () => {
      await api.close()
      api = await startBusinessServer(serverOptions)
      alice = await login('alice'); bob = await login('bob')
      const result = await request(`/tasks/${aliceTask}`, { token: alice })
      assert.equal(result.status, 200)
      assert.equal(result.body.status, 'completed')
      assert.match(result.body.result, /ALPHA_ONLY/)
      assert.equal((await request(`/tasks/${aliceTask}`, { token: bob })).status, 404)
    })
  } finally {
    await api?.close()
    await model?.close()
    report.passed = report.checks.length === 9 && report.checks.every(check => check.passed)
    report.modelRequests = model?.requests.length ?? 0
    report.limitations = [
      'Inference is simulated; no real model quality, credentials or billing validation.',
      'Per-task processes and separate homes are not OS/container security isolation.',
      'Fixture accounts, local JSON storage, bounded test traffic; not a production application.',
      'Cancellation terminates a dedicated runtime; SDK per-session cancellation remains unavailable.',
      'No interactive approval, live-token stream, crash recovery of active jobs or load testing.',
    ]
    await writeFile(join(artifactRoot, 'report.json'), `${JSON.stringify(report, null, 2)}\n`)
    await writeFile(join(project, '.artifacts/latest.json'), `${JSON.stringify(report, null, 2)}\n`)
    console.log(`Verification report: ${join(artifactRoot, 'report.json')}`)
  }
})
