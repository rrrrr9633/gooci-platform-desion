import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { createServer } from 'node:http'
import { once } from 'node:events'
import WebSocket from 'ws'

export async function eventually(check, timeout = 15000) {
  const end = Date.now() + timeout
  while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 40)) }
  throw new Error('Expected native model behavior did not arrive')
}
export async function rpc(user, method, args = {}) {
  const response = await user.request('/api/' + method, 'POST', { type: 'client-request', rpcId: randomUUID(), method, payload: { args } })
  if (response.status === 403 && response.body.error === 'SETTINGS_FORBIDDEN') return { ok: false, error: { code: response.body.error, message: response.body.message } }
  assert.equal(response.status, 200, response.text + '\n' + user.diagnostics())
  return response.body.result
}
export function success(result) { assert.equal(result.ok, true, JSON.stringify(result)); return result.value }
export async function follow(app, user, sessionId) {
  const socket = new WebSocket(app.url.replace('http:', 'ws:') + '/api/remote.mux', { headers: { cookie: user.cookie, origin: app.url } })
  const frames = []
  socket.on('message', data => frames.push(JSON.parse(data.toString())))
  await once(socket, 'open', { signal: AbortSignal.timeout(10000) })
  socket.send(JSON.stringify({ type: 'open', streamId: randomUUID(), endpoint: 'session/follow', payload: { args: { request: { address: { kind: 'session', sessionId }, assistantStream: true } } } }))
  try {
    await eventually(() => { if (frames.some(frame => frame.type === 'error')) throw new Error(JSON.stringify(frames)); return frames.some(frame => frame.type === 'item') })
  } catch (error) { socket.terminate(); throw error }
  return { socket, frames }
}
export async function fixture({ tools = {} } = {}) {
  const calls = []
  const emitted = new Set()
  const server = createServer(async (request, response) => {
    if (request.headers['content-type']?.startsWith('multipart/form-data')) {
      request.resume(); response.writeHead(404, { 'content-type': 'application/json' }); response.end(JSON.stringify({ error: { type: 'not_found_error', message: 'Files API is not available in this fixture' } })); return
    }
    let raw = ''
    for await (const chunk of request) raw += chunk
    const body = JSON.parse(raw)
    const record = { key: request.headers['x-api-key'], body, disconnected: false }
    calls.push(record)
    response.on('close', () => { record.disconnected = true })
    const label = body.messages.flatMap(message => Array.isArray(message.content) ? message.content : []).findLast(block => block.type === 'text' && /^(USER_|CANCEL_CALL|ERROR_CALL)/.test(block.text))?.text ?? 'AUXILIARY'
    if (label.includes('ERROR_CALL')) {
      response.writeHead(401, { 'content-type': 'application/json' }); response.end(JSON.stringify({ type: 'error', error: { type: 'authentication_error', message: 'echoed-secret-' + record.key } })); return
    }
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    if (label.includes('CANCEL_CALL')) { response.flushHeaders(); return }
    const text = 'REPLY_' + label
    const tool = tools[label]
    if (tool && !emitted.has(label)) {
      emitted.add(label)
      const events = [
        { type: 'message_start', message: { id: randomUUID(), model: body.model, usage: { input_tokens: 3, output_tokens: 0 } } },
        { type: 'content_block_start', index: 0, content_block: { type: 'tool_use', id: randomUUID(), name: tool.name ?? tool, input: {} } },
        { type: 'content_block_delta', index: 0, delta: { type: 'input_json_delta', partial_json: JSON.stringify(tool.args ?? {}) } },
        { type: 'content_block_stop', index: 0 },
        { type: 'message_delta', delta: { stop_reason: 'tool_use' }, usage: { output_tokens: 1 } },
        { type: 'message_stop' },
      ]
      response.end(events.map(event => `event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`).join('')); return
    }
    const events = [
      { type: 'message_start', message: { id: randomUUID(), model: body.model, usage: { input_tokens: 3, output_tokens: 0 } } },
      { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } },
      { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text } },
      { type: 'content_block_stop', index: 0 },
      { type: 'message_delta', delta: { stop_reason: 'end_turn' }, usage: { output_tokens: 1 } },
      { type: 'message_stop' },
    ]
    response.end(events.map(event => `event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`).join(''))
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { calls, url: `http://127.0.0.1:${server.address().port}`, close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }) }
}

