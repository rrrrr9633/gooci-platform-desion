import { request, type IncomingMessage, type ServerResponse } from 'node:http'
import type { Duplex } from 'node:stream'
import type { Channel } from './gooci-classic-pool.ts'

/** Never send the user's browser cookie or any client-supplied identity to the child. */
function upstream(req: IncomingMessage, channel: Channel, upgrade = false) {
  const headers: Record<string, string> = {
    host: `127.0.0.1:${channel.port}`,
    'x-classic-internal': channel.secret,
  }
  for (const key of ['content-type', 'content-length', 'content-disposition', 'accept', 'range']) {
    const value = req.headers[key]
    if (typeof value === 'string') headers[key] = value
  }
  if (upgrade) {
    headers.connection = 'Upgrade'
    headers.upgrade = 'websocket'
    for (const key of ['sec-websocket-key', 'sec-websocket-version', 'sec-websocket-extensions', 'sec-websocket-protocol']) {
      const value = req.headers[key]
      if (typeof value === 'string') headers[key] = value
    }
  }
  const url = new URL(req.url!, 'http://localhost')
  // Uploads carry the session and original filename in the query. Never pass
  // through browser-generation or identity parameters to an employee process.
  const query = new URLSearchParams()
  if (!upgrade) {
    for (const key of ['sessionId', 'name']) {
      const value = url.searchParams.get(key)
      if (value !== null) query.set(key, value)
    }
  }
  const path = url.pathname + (query.size ? `?${query}` : '')
  return request({ host: '127.0.0.1', port: channel.port, agent: false, path, method: req.method, headers })
}

export function sendHttp(req: IncomingMessage, res: ServerResponse, channel: Channel) {
  const target = upstream(req, channel)
  res.once('close', () => target.destroy())
  const failed = () => {
    if (res.headersSent) res.destroy()
    else { res.writeHead(502); res.end() }
  }
  target.once('error', failed)
  target.once('response', response => {
    response.once('error', failed)
    for (const key of ['content-type', 'content-disposition', 'content-security-policy', 'x-content-type-options']) {
      const value = response.headers[key]
      if (value) res.setHeader(key, value)
    }
    res.writeHead(response.statusCode ?? 502)
    response.pipe(res)
  })
  req.pipe(target)
}

export function sendStream(req: IncomingMessage, socket: Duplex, head: Buffer, channel: Channel) {
  const target = upstream(req, channel, true)
  socket.once('close', () => target.destroy())
  target.once('error', () => socket.destroy())
  target.once('response', response => { response.destroy(); socket.destroy() })
  target.once('upgrade', (response, stream, bytes) => {
    stream.once('error', () => socket.destroy())
    stream.once('close', () => socket.destroy())
    socket.once('close', () => stream.destroy())
    if (socket.destroyed || response.statusCode !== 101) { stream.destroy(); return }
    const headers = ['HTTP/1.1 101 Switching Protocols', 'Connection: Upgrade', 'Upgrade: websocket']
    for (const key of ['sec-websocket-accept', 'sec-websocket-extensions', 'sec-websocket-protocol']) {
      const value = response.headers[key]
      if (value) headers.push(`${key}: ${value}`)
    }
    socket.write(headers.join('\r\n') + '\r\n\r\n')
    if (bytes.length) socket.write(bytes)
    if (head.length) stream.write(head)
    socket.pipe(stream).pipe(socket)
  })
  target.end()
}
