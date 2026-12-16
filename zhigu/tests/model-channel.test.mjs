import test from 'node:test'
import assert from 'node:assert/strict'
import { Duplex } from 'node:stream'
import { ModelChannel } from '../packages/gooci-dsh-multi-tenant-plugin/src/model-channel.mjs'

function pair(config = {}) {
  let left, right
  const side = peer => new Duplex({ read() {}, write(data, _encoding, done) {
    // Split through UTF-8 code points as a real byte stream may do.
    for (let offset = 0; offset < data.length; offset += 2) peer().push(data.subarray(offset, offset + 2))
    done()
  } })
  left = side(() => right); right = side(() => left)
  return [new ModelChannel(left, config), new ModelChannel(right, config)]
}

test('private model channel queues catalog fanout, preserves UTF-8 and applies stream backpressure', async () => {
  const [client, host] = pair({ maxCalls: 2 })
  let active = 0, peak = 0
  try {
    host.serve(async (_method, payload, _signal, emit) => {
      active++; peak = Math.max(peak, active)
      try { await emit('模型-' + payload.index) } finally { active-- }
    })
    const result = await Promise.all(Array.from({ length: 80 }, (_, index) => client.request('catalog', { index })))
    assert.deepEqual(result, Array.from({ length: 80 }, (_, index) => '模型-' + index))
    assert.ok(peak <= 2)
    assert.equal(client.pending.size, 0)
    let consumed = false, advanced = false
    host.serve(async (_method, _payload, _signal, emit) => { await emit('first'); advanced = true; await emit('second'); consumed = true })
    const stream = client.values('stream', {})
    assert.equal((await stream.next()).value, 'first')
    assert.equal(advanced, false)
    assert.equal((await stream.next()).value, 'second')
    assert.equal(consumed, false)
    assert.equal((await stream.next()).done, true)
    assert.equal(consumed, true)
  } finally { client.close(); host.close() }
})

test('private model channel propagates cancellation, rejects oversized frames and releases disconnected callers', async () => {
  const [client, host] = pair({ maxCalls: 1, maxBytes: 4096 })
  try {
    let cancelled = false
    let started
    const ready = new Promise(resolve => { started = resolve })
    host.serve(async (_method, _payload, signal) => {
      started()
      await new Promise(resolve => signal.addEventListener('abort', () => { cancelled = true; resolve() }, { once: true }))
    })
    const controller = new AbortController()
    const active = client.request('stream', {}, controller.signal)
    await ready
    const queuedController = new AbortController()
    const queued = client.request('catalog', {}, queuedController.signal)
    queuedController.abort()
    await assert.rejects(queued, { name: 'AbortError' })
    controller.abort()
    await assert.rejects(active, { name: 'AbortError' })
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(cancelled, true)
    assert.equal(client.waiters.size, 0)
    await assert.rejects(client.request('catalog', { text: 'a'.repeat(4096) }), { code: 'MODEL_PAYLOAD_TOO_LARGE' })
    const disconnected = client.request('catalog', {})
    client.close(); host.close()
    await assert.rejects(disconnected, { code: 'MODEL_CHANNEL_CLOSED' })
  } finally { client.close(); host.close() }
})
