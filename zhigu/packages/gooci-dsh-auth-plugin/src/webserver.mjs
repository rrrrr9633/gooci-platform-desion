import WebServer from '@deepseek-ai/dsh-host-webserver'

/** Replace the WebServer provider through a Cordis patch, never patch an instance. */
export default class AuthenticatedWebServer extends WebServer {
  static inject = ['goociAuth', 'goociTenancy']
  goociAuthenticated = true
  constructor(ctx, config) {
    super(ctx, config)
    this.auth = ctx.goociAuth
    this.tenancy = ctx.goociTenancy
  }
  async handle(request, response, publicStaticRequest) {
    this.auth.bind(this)
    const task = this.auth.dispatch(request, response, session => this.tenancy.http(request, response, session), publicStaticRequest)
    this.auth.pending.add(task)
    try { await task } finally { this.auth.pending.delete(task) }
  }
  register(route) { return super.register({ ...route, handler: (req, res) => this.handle(req, res) }) }
  registerFallback(handler) {
    // Only the exact public metadata paths can reach the original static fallback.
    return super.registerFallback((req, res) => this.handle(req, res, () => handler(req, res)))
  }
  registerUpgrade(route) {
    return super.registerUpgrade({ ...route, handler: async (req, socket, head) => {
      this.auth.bind(this)
      try {
        this.auth.trust(req, true)
        const embedded = await this.auth.integration?.upgrade(req)
        const session = embedded === undefined ? await this.auth.authenticate(req) : embedded
        if (!session) { socket.end('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n'); return }
        await this.tenancy.upgrade(req, socket, head, session)
      } catch {
        socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n')
      }
    } })
  }
}
