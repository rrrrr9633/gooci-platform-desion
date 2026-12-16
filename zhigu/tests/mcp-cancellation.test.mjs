import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { randomUUID } from 'node:crypto'
import { connectMcp } from '../packages/gooci-dsh-access-control-plugin/src/mcp.mjs'
import { QueryScheduler } from '../packages/gooci-dsh-dashboard-plugin/src/scheduler.mjs'

for (const phase of ['initialize', 'tools/list']) test(`SSE cancellation during ${phase} releases query slots before the discovery timeout`, { timeout: 25000 }, async () => {
  const channels = new Map(), scheduler = new QueryScheduler(), principal = { tenantId: 't', userId: 'u' }
  let blocked = 0, hold = true, ready
  const waiting = new Promise(resolve => { ready = resolve })
  const server = createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost')
    if (req.method === 'GET' && url.pathname === '/sse') {
      const id = randomUUID(); channels.set(id, res)
      res.writeHead(200, { 'content-type': 'text/event-stream' })
      res.write(`event: endpoint\ndata: /messages?sessionId=${id}\n\n`)
      res.on('close', () => channels.delete(id)); return
    }
    if (req.method !== 'POST') { res.writeHead(405).end(); return }
    let raw = ''; for await (const chunk of req) raw += chunk
    const message = JSON.parse(raw)
    res.writeHead(202).end()
    if (message.id === undefined) return
    if (hold && message.method === phase) { if (++blocked === 2) ready(); return }
    const result = message.method === 'initialize'
      ? { protocolVersion: '2024-11-05', capabilities: { tools: {} }, serverInfo: { name: 'cancellation-fixture', version: '1' } }
      : { tools: [] }
    channels.get(url.searchParams.get('sessionId'))?.write(`event: message\ndata: ${JSON.stringify({ jsonrpc: '2.0', id: message.id, result })}\n\n`)
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const config = { url: `http://127.0.0.1:${server.address().port}/sse`, transport: 'sse' }
  const controllers = [new AbortController(), new AbortController()]
  const attempts = controllers.map(controller => scheduler.run(principal, controller.signal, async () => {
    const connection = await connectMcp({ ...config, signal: controller.signal })
    await connection.client.close()
  }))
  const settled = Promise.allSettled(attempts)
  try {
    await waiting
    hold = false
    for (const controller of controllers) controller.abort()
    let timer
    try {
      await Promise.race([settled, new Promise((_, reject) => { timer = setTimeout(() => reject(Error('Cancelled discovery still holds a query slot')), 1000) })])
    } finally { clearTimeout(timer) }
    const next = await scheduler.run(principal, AbortSignal.timeout(1500), () => connectMcp(config))
    await next.client.close()
    assert.deepEqual((await settled).map(r => r.status), ['rejected', 'rejected'])
  } finally {
    scheduler.close()
    await new Promise(resolve => { server.close(resolve); server.closeAllConnections() })
    await settled
  }
})
