import { Service } from '@deepseek-ai/cordis'
import WebServer from '@deepseek-ai/dsh-host-webserver'

/** Native route carrier inside the public DSH process. Opens no socket or port. */
export default class UserWebServer extends WebServer {
  constructor(ctx, config) {
    super(ctx, config)
    this.routes = new Map(); this.upgradeRoutes = new Map()
  }
  async [Service.init]() {}
  get port() { return this.ctx.goociUser.transport.port }
  get host() { return this.ctx.goociUser.transport.host }
  get protocol() { return this.ctx.goociUser.transport.protocol }
  register(route) {
    const key = `${route.kind}:${route.path}`
    if (this.routes.has(key)) throw new Error(`Duplicate user route: ${key}`)
    this.routes.set(key, route)
    return () => this.routes.delete(key)
  }
  registerUpgrade(route) {
    if (this.upgradeRoutes.has(route.path)) throw new Error(`Duplicate user upgrade: ${route.path}`)
    this.upgradeRoutes.set(route.path, route)
    return () => this.upgradeRoutes.delete(route.path)
  }
  registerFallback(handler) {
    if (this.fallbackHandler) throw new Error('Duplicate user fallback')
    this.fallbackHandler = handler
    return () => { this.fallbackHandler = undefined }
  }
  async dispatch(request, response) {
    const path = new URL(request.url, 'http://internal').pathname
    const exact = this.routes.get(`exact:${path}`)
    const prefix = [...this.routes.values()].filter(row => row.kind === 'prefix' && (path === row.path || path.startsWith(row.path + '/'))).sort((a, b) => b.path.length - a.path.length)[0]
    const handler = (exact ?? prefix)?.handler ?? this.fallbackHandler
    if (!handler) { response.writeHead(404); response.end(); return }
    await handler(request, response)
  }
  async upgrade(request, socket, head) {
    const route = this.upgradeRoutes.get(new URL(request.url, 'http://internal').pathname)
    if (!route) { socket.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n'); return }
    await route.handler(request, socket, head)
  }
}
