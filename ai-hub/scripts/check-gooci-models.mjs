// Companion to gooci/backend/check-managed-models.sh. Only synthetic input via stdin.
import { strict as assert } from 'node:assert'
import { goociModels, modelBridge } from '../packages/bundle/web-app/src/gooci-classic-models.ts'

let input = ''
for await (const chunk of process.stdin) input += chunk
const { port, actor, credential, routes, route, status } = JSON.parse(input)
assert(Number.isInteger(port) && port > 0 && port < 65536)
const send = goociModels(`http://127.0.0.1:${port}/api/cloud-launch/access`, actor.deploymentId, credential)
const signal = AbortSignal.timeout(12000)
const result = await send(actor, signal)
assert.equal(result.status, routes === null ? 403 : 200, 'catalog status')
if (routes === null) {
  assert.equal(await result.text(), '')
} else {
  assert.match(result.headers.get('cache-control'), /no-store/)
  assert.deepEqual(await result.json(), { enterpriseId: actor.enterpriseId, routes })
}
const [provider, model] = route.split('/')
const body = { model, stream: true, messages: [{ role: 'user', content: 'test' }] }
if (status !== 200) {
  // Simulate an already open conversation; the Java service must check again independently.
  const reply = await send(actor, signal, { provider, body })
  assert.equal(reply.status, status, 'server-side chat decision')
  assert.equal(await reply.text(), '', 'no upstream diagnostics returned')
} else {
  const bridge = await modelBridge(actor, send)
  try {
    assert.deepEqual(JSON.parse(bridge.env.GOOCI_MODEL_ROUTES), routes)
    const url = `http://127.0.0.1:${bridge.env.GOOCI_MODEL_PORT}/${provider}/chat/completions`
    const reply = await fetch(url, { signal, method: 'POST', body: JSON.stringify(body), headers: {
      'Content-Type': 'application/json', Authorization: `Bearer ${bridge.env.GOOCI_MODEL_CAP}`,
    } })
    assert.equal(reply.status, 200, 'worker chat')
    assert.equal(reply.headers.get('content-type'), 'text/event-stream')
    assert.equal(await reply.text(), 'data: {"choices":[{"delta":{"content":"你好"}}]}\n\ndata: [DONE]\n\n')
  } finally { bridge.close() }
}
