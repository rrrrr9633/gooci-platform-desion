import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http'

const boot = `history.replaceState(null,'','/');`
const types = new Map(Object.entries({
  html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8', js: 'text/javascript; charset=utf-8',
  mjs: 'text/javascript; charset=utf-8', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg',
  svg: 'image/svg+xml', webp: 'image/webp', woff: 'font/woff', woff2: 'font/woff2', json: 'application/json',
}))

export function pilotMime(path: string) {
  if (path.length > 512 || /(?:^|\/)(?:healthz?|readyz?|livez?|metrics|ping|status|actuator|probe)(?:\/|\.|$)/i.test(path)) return
  if (path === '/') return types.get('html')
  if (/^\/(?:assets|static)\/(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+$/.test(path)) {
    return types.get(path.split('.').pop()!)
  }
}

/** A single-use bootstrap creates a host-only cookie on a fresh origin. No platform HTTP state crosses upstream. */
export async function isolatedPage(proxy: (req: IncomingMessage, res: ServerResponse, path: string,
  mime: string, body?: Buffer) => Promise<void>) {
  const host = `${randomUUID()}.localhost`
  const init = randomUUID()
  const cookie = `pilot=${randomUUID()}`
  let used = false
  let origin = ''
  const server = createServer({ requestTimeout: 10000, headersTimeout: 5000 }, (req, res) => {
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('Referrer-Policy', 'no-referrer')
    res.setHeader('Cross-Origin-Opener-Policy', 'same-origin')
    res.setHeader('Cross-Origin-Resource-Policy', 'same-origin')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    res.setHeader('Content-Security-Policy', "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self'; object-src 'none'; worker-src 'none'; frame-ancestors 'none'; frame-src 'none'; base-uri 'none'; form-action 'self'")
    function deny(status = 403) {
      if (!res.headersSent) res.writeHead(status)
      res.end()
    }
    async function run() {
      const path = req.url ?? ''
      const h = req.headers
      if (!origin || `http://${h.host}` !== origin || h.authorization || h.upgrade || h['transfer-encoding']
        || (h.origin !== undefined && h.origin !== origin) || (req.method !== 'GET' && req.method !== 'POST')) return deny()
      if (!used && path === '/' && req.method === 'GET') {
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' })
        res.end(`<!doctype html><script>const id=location.hash.slice(1);${boot}if(id)fetch('/_activate',{method:'POST',headers:{'X-Pilot':id}}).then(r=>{if(r.ok)location.replace('/')})</script>`)
        return
      }
      if (!used && path === '/_activate' && req.method === 'POST' && h.origin === origin && h['x-pilot'] === init) {
        used = true
        res.writeHead(204, { 'Set-Cookie': `${cookie}; Path=/; HttpOnly; SameSite=Strict; Max-Age=300` })
        return res.end()
      }
      if (!used || h.cookie !== cookie || (h['sec-fetch-site'] && !['same-origin', 'none'].includes(h['sec-fetch-site']))) return deny()
      const api = /^\/api\/(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+$/.test(path)
      const asset = /^\/(?:assets|static)\/(?:[a-zA-Z0-9_-]+\/)*[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+$/.test(path)
      const mime = api ? 'application/json' : path === '/' ? types.get('html') : asset ? types.get(path.split('.').pop()!) : null
      if (!mime || /(?:^|\/)(?:healthz?|readyz?|livez?|metrics|ping|status|actuator|probe)(?:\/|\.|$)/i.test(path)
        || path.length > 512) return deny(404)
      let body: Buffer | undefined
      if (req.method === 'POST') {
        if (!api || h.origin !== origin || !/^application\/json(?:;\s*charset=utf-8)?$/i.test(h['content-type'] ?? '')
          || !(Number(h['content-length']) <= 16384)) return deny()
        const chunks: Buffer[] = []
        for await (const chunk of req) chunks.push(Buffer.from(chunk))
        body = Buffer.concat(chunks)
        JSON.parse(body.toString())
      } else if (Number(h['content-length'] ?? 0) !== 0) return deny()
      if (!res.destroyed) await proxy(req, res, path, mime, body)
    }
    void run().catch(() => deny(503))
  })
  server.maxConnections = 16
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  const address = server.address()
  if (!address || typeof address === 'string' || address.port < 49152) {
    server.close()
    throw new Error('No private ephemeral port')
  }
  origin = `http://${host}:${address.port}`
  const timer = setTimeout(close, 300000)
  function close() {
    clearTimeout(timer)
    server.close()
    server.closeAllConnections()
  }
  timer.unref()
  server.unref()
  return { url: `${origin}/#${init}`, close }
}
