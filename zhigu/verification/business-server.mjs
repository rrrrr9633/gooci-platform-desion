import { createServer } from 'node:http'
import { randomBytes, randomUUID, scryptSync, timingSafeEqual } from 'node:crypto'
import { mkdir, readFile, writeFile, rename, cp } from 'node:fs/promises'
import { join } from 'node:path'

/** Local proof server: fixture accounts, real authorization, persisted task records. */
export async function startBusinessServer({ root, templateHome, modelUrl, DeepSeekHarness, dshBin }) {
  await mkdir(root, { recursive: true })
  const accounts = new Map([
    ['alice', { tenant: 'tenant-a', salt: 'fixture-alice', password: 'alice-local-demo' }],
    ['bob', { tenant: 'tenant-b', salt: 'fixture-bob', password: 'bob-local-demo' }],
  ].map(([name, account]) => [name, { tenant: account.tenant, salt: account.salt, hash: scryptSync(account.password, account.salt, 32) }]))
  const orders = new Map([
    ['tenant-a', new Map([['shared-order', { id: 'shared-order', customer: 'ALPHA_ONLY', total: 128 }]])],
    ['tenant-b', new Map([
      ['shared-order', { id: 'shared-order', customer: 'BETA_ONLY', total: 256 }],
      ['bob-private', { id: 'bob-private', customer: 'BOB_PRIVATE', total: 512 }],
    ])],
  ])
  const sessions = new Map()
  const capabilities = new Map()
  const running = new Map()
  const records = new Map()
  const audit = []
  const fileFor = id => join(root, 'tasks', `${id}.json`)
  const persist = async record => {
    await mkdir(join(root, 'tasks'), { recursive: true })
    const temp = `${fileFor(record.id)}.${randomUUID()}.tmp`
    await writeFile(temp, `${JSON.stringify(record, null, 2)}\n`, { mode: 0o600 })
    await rename(temp, fileFor(record.id))
  }
  const tokenOf = request => request.headers.authorization?.replace(/^Bearer /, '')
  const send = (response, status, value) => {
    response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' })
    response.end(JSON.stringify(value))
  }
  const bodyOf = async request => {
    let raw = ''
    for await (const chunk of request) {
      raw += chunk
      if (raw.length > 16_384) throw new Error('Request too large')
    }
    return JSON.parse(raw || '{}')
  }
  const readTask = async (id, tenant) => {
    if (!/^[a-f0-9-]{36}$/.test(id)) return undefined
    let record = records.get(id)
    if (!record) {
      try { record = JSON.parse(await readFile(fileFor(id), 'utf8')) }
      catch (error) { if (error.code === 'ENOENT') return undefined; throw error }
    }
    return record.tenant === tenant ? record : undefined
  }

  let url
  async function execute(record, entry) {
    const taskRoot = join(root, 'workers', record.id)
    const workspace = join(taskRoot, 'workspace')
    const home = join(taskRoot, 'home')
    const token = randomBytes(32).toString('hex')
    try {
      await mkdir(workspace, { recursive: true })
      // Materialize local link dependencies: relative pnpm links break at a different depth.
      await cp(join(templateHome, 'profiles'), join(home, 'profiles'), { recursive: true, dereference: true })
      capabilities.set(token, { tenant: record.tenant, taskId: record.id, orderId: record.orderId })
      const harness = new DeepSeekHarness({
        dshBin, profile: 'gooci-verify', dshHome: home, processCwd: workspace, cwd: workspace,
        provider: 'deepseek-official', model: 'deepseek-v4-pro', maxTokens: 1024,
        initializeTimeoutMs: 20_000, requestTimeoutMs: 30_000,
        shutdownTimeoutMs: 1000, disposeEofGraceMs: 2000, disposeGraceMs: 2000,
        env: {
          PATH: process.env.PATH,
          DSH_TELEMETRY_DISABLED: '1',
          DEEPSEEK_API_KEY: 'local-fixture-no-external-call',
          DEEPSEEK_BASE_URL: modelUrl,
          GOOCI_BUSINESS_URL: url,
          GOOCI_TASK_TOKEN: token,
        },
      })
      entry.harness = harness
      if (entry.cancelRequested) return
      record.status = 'running'
      await persist(record)
      const result = await harness.run(`GOOCI_REQUEST:${JSON.stringify({ orderId: record.orderId })}`, {
        sessionId: 'conversation', // Same ID intentionally reused in separate homes.
      })
      if (!entry.cancelRequested) {
        // SDK run() resolves on idle, including model-error turns. Inspect durable outcome.
        const end = result.events.findLast(event => event.type === 'turn/end')
        record.turnEndReason = end?.data?.reason?.kind ?? 'missing-turn-end'
        record.status = record.turnEndReason === 'completed' ? 'completed' : 'failed'
        if (record.status === 'failed') record.error = { code: 'HARNESS_TURN_FAILED', reason: record.turnEndReason }
        record.result = result.finalResponse
        record.eventTypes = result.events.map(event => event.type)
      }
    } catch (error) {
      if (!entry.cancelRequested) {
        record.status = 'failed'
        record.error = { code: 'HARNESS_RUN_FAILED', message: 'AI task failed; consult local verification diagnostics.' }
        entry.error = String(error)
      }
    } finally {
      capabilities.delete(token)
      try {
        await entry.harness?.close()
        record.workerClosed = true
      } catch (error) {
        record.workerClosed = false
        record.status = 'failed'
        record.error = { code: 'WORKER_CLEANUP_FAILED' }
        entry.error = String(error)
      }
      if (entry.cancelRequested && record.workerClosed) record.status = 'cancelled'
      record.finishedAt = new Date().toISOString()
      await persist(record)
      running.delete(record.id)
    }
  }

  const server = createServer(async (request, response) => {
    try {
      const path = new URL(request.url, 'http://127.0.0.1').pathname
      if (path === '/login' && request.method === 'POST') {
        const { username, password } = await bodyOf(request)
        const account = accounts.get(username)
        if (!account || typeof password !== 'string' || !timingSafeEqual(account.hash, scryptSync(password, account.salt, 32))) {
          send(response, 401, { error: 'invalid_credentials' }); return
        }
        const token = randomBytes(32).toString('hex')
        sessions.set(token, { tenant: account.tenant })
        send(response, 200, { token }); return
      }
      if (path.startsWith('/internal/orders/') && request.method === 'GET') {
        const capability = capabilities.get(tokenOf(request))
        if (!capability) { send(response, 401, { error: 'unauthorized' }); return }
        const orderId = decodeURIComponent(path.slice('/internal/orders/'.length))
        const order = orderId === capability.orderId ? orders.get(capability.tenant)?.get(orderId) : undefined
        audit.push({ taskId: capability.taskId, tenant: capability.tenant, orderId, allowed: Boolean(order) })
        send(response, order ? 200 : 404, order ?? { error: 'not_found' }); return
      }
      const principal = sessions.get(tokenOf(request))
      if (!principal) { send(response, 401, { error: 'unauthorized' }); return }
      if (path === '/tasks' && request.method === 'POST') {
        const body = await bodyOf(request)
        if (Object.keys(body).some(key => key !== 'orderId') || typeof body.orderId !== 'string' || !/^[a-z0-9-]{1,60}$/.test(body.orderId)) {
          send(response, 400, { error: 'invalid_request' }); return
        }
        const record = { id: randomUUID(), tenant: principal.tenant, orderId: body.orderId, status: 'queued' }
        records.set(record.id, record)
        await persist(record)
        const entry = { cancelRequested: false }
        running.set(record.id, entry)
        entry.done = execute(record, entry)
        // Attach a rejection handler immediately; closing the server surfaces disk failures.
        entry.done.catch(error => { entry.error = String(error) })
        send(response, 202, { id: record.id, status: record.status }); return
      }
      const match = path.match(/^\/tasks\/([a-f0-9-]+)(\/cancel)?$/)
      if (match) {
        const record = await readTask(match[1], principal.tenant)
        if (!record) { send(response, 404, { error: 'not_found' }); return }
        if (!match[2] && request.method === 'GET') { send(response, 200, record); return }
        if (match[2] && request.method === 'POST') {
          const entry = running.get(record.id)
          if (!entry) { send(response, 409, { error: 'already_finished' }); return }
          entry.cancelRequested = true
          // One runtime per task: terminating it cannot cancel another customer's task.
          await entry.harness?.close()
          await entry.done
          send(response, 200, record); return
        }
      }
      send(response, 404, { error: 'not_found' })
    } catch (error) {
      audit.push({ failure: String(error) })
      send(response, 500, { error: 'internal_error' })
    }
  })
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve) })
  url = `http://127.0.0.1:${server.address().port}`
  return {
    url, audit, records, capabilities, running,
    async close() {
      await Promise.all([...running.values()].map(async entry => {
        entry.cancelRequested = true
        await entry.harness?.close()
        await entry.done
      }))
      await new Promise(resolve => { server.close(resolve); server.closeAllConnections() })
    },
  }
}
