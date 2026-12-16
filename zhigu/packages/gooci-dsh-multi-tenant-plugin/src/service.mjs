import { randomUUID } from 'node:crypto'
import { requireStore } from '@gooci/dsh-storage'
import { HttpError } from '@gooci/dsh-auth-plugin/http'
import { PersonalRuntimes } from './runtimes.mjs'
import { SingleProcessRuntimes } from './single-runtimes.mjs'
import { proxyHttp, proxyUpgrade } from './proxy.mjs'

/** Organization membership and user-owned native services behind authenticated admission. */
export class TenantService {
  constructor(store, auth, config, logger) {
    this.store = requireStore(store)
    this.auth = auth
    this.runtimeMode = config.runtimeMode
    const Runtime = config.runtimeMode === 'process' ? PersonalRuntimes : SingleProcessRuntimes
    this.runtimes = new Runtime({ ...config,
      modelAdministrator: async () => {
        const administrator = await this.store.getSuperAdmin()
        return administrator && this.store.getPrincipal(administrator.id)
      },
      modelPrincipal: (userId, tenantId) => this.store.getPrincipal(userId, tenantId),
      accessControl: config.context.goociAccessControl,
    }, logger)
  }
  async enroll({ username, passwordHash }) {
    const userId = randomUUID(), tenantId = randomUUID(), now = Date.now()
    await this.store.createAccount({
      user: { id: userId, username, passwordHash, disabled: false, createdAt: now },
      tenant: { id: tenantId, name: `${username} 的组织`, createdAt: now },
    })
    return { userId, tenantId, username, role: 'user' }
  }
  async runtime(session) {
    const runtime = await this.runtimes.get(session.principal)
    // A user may log out while a cold runtime is being created.
    if (!await this.store.getSession(session.tokenHash, Date.now())) throw new HttpError(401, 'LOGIN_REQUIRED', '请重新登录。')
    return runtime
  }
  async http(request, response, session) {
    const runtime = await this.runtime(session)
    if (!runtime.webServer) return proxyHttp(request, response, runtime, session, this.auth)
    request.headers.cookie = runtime.cookie
    request.url = withoutToken(request.url)
    const release = this.auth.track(session, () => response.destroy())
    response.once('finish', release); response.once('close', release)
    await runtime.webServer.dispatch(request, response)
  }
  async upgrade(request, socket, head, session) {
    const runtime = await this.runtime(session)
    if (!runtime.webServer) return proxyUpgrade(request, socket, head, runtime, session, this.auth)
    request.headers.cookie = runtime.cookie
    request.url = withoutToken(request.url)
    const release = this.auth.track(session, () => socket.destroy())
    socket.once('close', release)
    await runtime.webServer.upgrade(request, socket, head)
  }
  async close() { await this.runtimes.close() }
}

function withoutToken(url) {
  const index = url.indexOf('?')
  if (index < 0) return url
  const query = url.slice(index + 1).split('&').filter(part => { try { return decodeURIComponent(part.split('=')[0]) !== 'token' } catch { return true } }).join('&')
  return url.slice(0, index) + (query ? '?' + query : '')
}
