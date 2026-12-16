import { request as httpRequest } from 'node:http'

const hopHeaders = new Set(['connection', 'keep-alive', 'proxy-authenticate', 'proxy-authorization', 'te', 'trailer', 'transfer-encoding', 'upgrade'])
function headersFor(request, runtime, upgrade) {
  const headers = { ...request.headers }
  for (const name of Object.keys(headers)) if (hopHeaders.has(name) || name.startsWith('x-forwarded-') || name === 'forwarded' || name === 'authorization') delete headers[name]
  headers.host = new URL(runtime.origin).host
  headers.origin = runtime.origin
  headers.cookie = runtime.cookie
  if (upgrade) { headers.connection = 'Upgrade'; headers.upgrade = 'websocket' }
  return headers
}
function pathFor(request) {
  // DSH's /plugins/??moduleA,moduleB syntax is not a form query. Preserve its
  // exact bytes; URLSearchParams serialization would break the native loader.
  const index = request.url.indexOf('?')
  if (index < 0) return request.url
  const query = request.url.slice(index + 1).split('&').filter(part => {
    try { return decodeURIComponent(part.split('=')[0]) !== 'token' } catch { return true }
  }).join('&')
  return request.url.slice(0, index) + (query ? '?' + query : '')
}
export function proxyHttp(request, response, runtime, session, auth) {
  return new Promise(resolve => {
    const upstream = httpRequest(runtime.origin + pathFor(request), { method: request.method, headers: headersFor(request, runtime, false) })
    const release = auth.track(session, () => { upstream.destroy(); response.destroy() })
    const done = () => { release(); resolve() }
    response.once('close', () => { upstream.destroy(); done() })
    upstream.on('response', incoming => {
      const headers = { ...incoming.headers, 'cache-control': 'no-store' }
      delete headers['set-cookie']
      for (const key of hopHeaders) delete headers[key]
      response.writeHead(incoming.statusCode, headers)
      incoming.on('error', () => response.destroy())
      incoming.pipe(response)
      incoming.once('end', done)
    })
    upstream.on('error', () => {
      if (!response.headersSent) response.writeHead(502, { 'content-type': 'text/plain; charset=utf-8' })
      response.end('工作空间连接中断，请刷新后重试。')
      done()
    })
    request.on('aborted', () => upstream.destroy())
    request.pipe(upstream)
  })
}
export function proxyUpgrade(request, socket, head, runtime, session, auth) {
  return new Promise(resolve => {
    const upstream = httpRequest(runtime.origin + pathFor(request), { method: 'GET', headers: headersFor(request, runtime, true) })
    let peer
    const release = auth.track(session, () => { upstream.destroy(); peer?.destroy(); socket.destroy() })
    socket.once('close', () => { release(); upstream.destroy(); peer?.destroy() })
    upstream.on('upgrade', (response, connected, buffered) => {
      peer = connected
      const headers = Object.entries(response.headers).filter(([name]) => name !== 'set-cookie').map(([name, value]) => `${name}: ${value}`).join('\r\n')
      socket.write(`HTTP/1.1 101 Switching Protocols\r\n${headers}\r\n\r\n`)
      if (head.length) peer.write(head)
      if (buffered.length) socket.write(buffered)
      peer.on('error', () => socket.destroy())
      socket.on('error', () => peer.destroy())
      peer.once('close', () => socket.destroy())
      socket.pipe(peer).pipe(socket)
      resolve()
    })
    const fail = () => { release(); socket.destroy(); resolve() }
    upstream.on('response', incoming => { incoming.resume(); fail() })
    upstream.on('error', fail)
    upstream.end()
  })
}
