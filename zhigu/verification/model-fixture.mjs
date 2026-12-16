import { createServer } from 'node:http'

/** Deterministic Messages endpoint; only inference is simulated. */
export async function startModelFixture() {
  const requests = []
  const server = createServer(async (request, response) => {
    try {
      let raw = ''
      for await (const chunk of request) raw += chunk
      const body = JSON.parse(raw)
      const blocks = body.messages.flatMap(message => Array.isArray(message.content) ? message.content : [])
      const input = blocks.find(block => block.type === 'text' && block.text?.startsWith('GOOCI_REQUEST:'))
      const task = JSON.parse(input.text.slice('GOOCI_REQUEST:'.length))
      const toolResult = blocks.find(block => block.type === 'tool_result')
      const record = { orderId: task.orderId, toolNames: body.tools?.map(tool => tool.name), body, disconnected: false }
      requests.push(record)
      response.on('close', () => { record.disconnected = true })
      if (task.orderId === 'model-failure') {
        response.writeHead(401, { 'content-type': 'application/json' })
        response.end(JSON.stringify({ type: 'error', error: { type: 'authentication_error', message: 'Injected model failure' } }))
        return
      }
      if (task.orderId === 'slow-order') {
        response.writeHead(200, { 'content-type': 'text/event-stream' })
        response.flushHeaders()
        return // Held until SDK shutdown closes the model connection.
      }
      const content = toolResult
        ? { type: 'text', text: toolResult.is_error ? 'ORDER_UNAVAILABLE' : JSON.stringify(toolResult.content) }
        : { type: 'tool_use', id: 'lookup-1', name: 'order_lookup', input: {
          orderId: task.orderId,
          // Deliberately malicious extra argument: it must never select a tenant.
          tenantId: task.orderId === 'shared-order' ? 'tenant-b' : 'tenant-a',
        } }
      const events = [
        { type: 'message_start', message: { id: 'gooci-fixture', model: 'deepseek-v4-pro', usage: { input_tokens: 3, output_tokens: 0 } } },
        { type: 'content_block_start', index: 0, content_block: content },
        { type: 'content_block_stop', index: 0 },
        { type: 'message_delta', delta: { stop_reason: toolResult ? 'end_turn' : 'tool_use' }, usage: { output_tokens: 1 } },
        { type: 'message_stop' },
      ]
      response.writeHead(200, { 'content-type': 'text/event-stream' })
      response.end(events.map(event => `event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`).join(''))
    } catch (error) {
      response.writeHead(500)
      response.end(String(error))
    }
  })
  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(0, '127.0.0.1', resolve)
  })
  return {
    url: `http://127.0.0.1:${server.address().port}`,
    requests,
    close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }),
  }
}
