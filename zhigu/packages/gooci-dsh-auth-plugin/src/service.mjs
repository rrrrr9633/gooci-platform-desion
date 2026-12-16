import { createHash, randomBytes } from 'node:crypto'
import { requireStore, StoreConflict, StoreProtected, StoreAccessError } from '@gooci/dsh-storage'
import { credentials, hashPassword, verifyPassword } from './password.mjs'
import { HttpError, json, html, onlyKeys, positiveInteger, readJson } from './http.mjs'
import { adminPage, adminScript, adminStyles } from '@gooci/dsh-ui-plugin/admin'
import { loginPage, loginScript, styles, theme } from '@gooci/dsh-ui-plugin/login'
import { brandAssets } from '@gooci/dsh-ui-plugin/branding'

const digest = value => createHash('sha256').update(value).digest('hex')
// Browser install metadata is shared static content, never tenant data.
const publicMetadata = new Set(['/manifest.webmanifest'])

/** Authentication gates DSH's public WebServer; feature routes are protected by default. */
export class AuthService {
  constructor(store, config = {}, logger = console) {
    this.store = requireStore(store)
    this.logger = logger
    this.config = {
      publicOrigin: config.publicOrigin,
      sessionTtlMs: positiveInteger(config.sessionTtlMs, 86_400_000, 'sessionTtlMs', 2_592_000_000),
      loginWindowMs: positiveInteger(config.loginWindowMs, 900_000, 'loginWindowMs'),
      loginAttempts: positiveInteger(config.loginAttempts, 10, 'loginAttempts'),
      ipAttempts: positiveInteger(config.ipAttempts, 60, 'ipAttempts'),
    }
    if (this.config.publicOrigin !== undefined) {
      const origin = new URL(this.config.publicOrigin)
      if (!['https:', 'http:'].includes(origin.protocol) || origin.href !== `${origin.origin}/` || origin.username || origin.password) throw new Error('publicOrigin must be an HTTP(S) origin without path, query or credentials')
    }
    this.routes = []
    this.assets = new Map([...brandAssets, ['/assets/gooci-login.js', ['text/javascript', loginScript]], ['/assets/gooci.css', ['text/css', styles]], ['/assets/gooci-theme.css', ['text/css', theme]], ['/assets/gooci-admin.js', ['text/javascript', adminScript]], ['/assets/gooci-admin.css', ['text/css', adminStyles]]])
    this.activePasswordOps = 0
    this.pending = new Set()
    this.activeSessions = new Map()
  }

  /** Register a feature API. There is deliberately no unauthenticated route option. */
  route(method, pattern, handler) {
    const route = { method, pattern, handler }
    this.routes.push(route)
    return () => { this.routes = this.routes.filter(item => item !== route) }
  }
  asset(path, type, content) {
    if (!path.startsWith('/assets/') || this.assets.has(path)) throw new Error('Duplicate or invalid public asset')
    this.assets.set(path, [type, content])
    return () => this.assets.delete(path)
  }
  enrollment(handler) {
    if (this.enroll) throw new Error('An account provisioner is already registered')
    this.enroll = handler
    return () => { this.enroll = undefined }
  }
  /** Bind to the DSH-owned WebServer; this plugin never opens a listener. */
  bind(webServer) {
    if (!this.enroll) throw new Error('User administration requires an account provisioner')
    const host = webServer.host.includes(':') ? `[${webServer.host}]` : webServer.host
    this.origin = this.config.publicOrigin ? new URL(this.config.publicOrigin).origin : `${webServer.protocol}//${host}:${webServer.port}`
    this.cookieName = this.origin.startsWith('https:') ? '__Host-gooci-session' : 'gooci-session'
  }
  trust(request, upgrade = false, external = false) {
    if (!this.origin || request.headers.host !== new URL(this.origin).host) throw new HttpError(403, 'INVALID_HOST', '请求来源无效。')
    if (!request.url?.startsWith('/') || request.url.startsWith('//')) throw new HttpError(400, 'INVALID_URL', '请求地址无效。')
    if (external) return
    const origin = request.headers.origin
    if ((upgrade || !['GET', 'HEAD'].includes(request.method)) && origin !== this.origin) throw new HttpError(403, 'INVALID_ORIGIN', '请求来源无效。')
    if ((origin && origin !== this.origin) || request.headers['sec-fetch-site'] === 'cross-site') throw new HttpError(403, 'INVALID_ORIGIN', '请求来源无效。')
  }
  track(session, close) {
    let entries = this.activeSessions.get(session.tokenHash)
    if (!entries) this.activeSessions.set(session.tokenHash, entries = new Set())
    entries.add(close)
    let checking = false
    const timer = setInterval(async () => {
      if (checking) return
      checking = true
      try { if (!await this.store.getSession(session.tokenHash, Date.now())) close() }
      catch { close() } finally { checking = false }
    }, 1000)
    timer.unref()
    return () => { clearInterval(timer); entries.delete(close); if (!entries.size) this.activeSessions.delete(session.tokenHash) }
  }
  revoke(hash) { for (const close of this.activeSessions.get(hash) ?? []) close() }
  cookie(token, maxAge) {
    return `${this.cookieName}=${token}; Path=/; HttpOnly; SameSite=Strict; Max-Age=${maxAge}${this.origin.startsWith('https:') ? '; Secure' : ''}`
  }
  token(request) {
    const matches = (request.headers.cookie ?? '').split(';').map(value => value.trim()).filter(value => value.startsWith(`${this.cookieName}=`))
    if (matches.length !== 1) return undefined
    const token = matches[0].slice(this.cookieName.length + 1)
    return /^[A-Za-z0-9_-]{43}$/.test(token) ? token : undefined
  }
  async authenticate(request) {
    if (request.headers.authorization?.startsWith('Bearer ')) {
      const value = request.headers.authorization.slice(7)
      if (!/^[A-Za-z0-9_-]{43}$/.test(value)) return undefined
      const session = await this.store.getSession(digest(value), Date.now())
      return session?.principal.integration ? session : undefined
    }
    const token = this.token(request)
    const session = token ? await this.store.getSession(digest(token), Date.now()) : undefined
    return session?.principal.integration ? undefined : session
  }
  async issueSession(principal, response, previousToken) {
    if (previousToken) { await this.store.deleteSession(digest(previousToken)); this.revoke(digest(previousToken)) }
    const token = randomBytes(32).toString('base64url')
    const now = Date.now()
    await this.store.deleteExpiredSessions(now)
    await this.store.putSession({ tokenHash: digest(token), userId: principal.userId, tenantId: principal.tenantId, createdAt: now, expiresAt: now + this.config.sessionTtlMs })
    response.setHeader('set-cookie', this.cookie(token, Math.floor(this.config.sessionTtlMs / 1000)))
  }
  async passwordOperation(task) {
    if (this.activePasswordOps >= 8) throw new HttpError(429, 'BUSY', '服务繁忙，请稍后重试。')
    this.activePasswordOps++
    try { return await task() } finally { this.activePasswordOps-- }
  }
  async credentialRequest(request, response) {
    const ip = request.socket.remoteAddress ?? 'unknown'
    if (!await this.store.consumeLoginAttempt(digest(`ip:${ip}`), Date.now(), this.config.loginWindowMs, this.config.ipAttempts)) throw new HttpError(429, 'RATE_LIMITED', '尝试过于频繁，请稍后重试。')
    const body = await readJson(request, 4096)
    onlyKeys(body, ['username', 'password', 'tenantId'])
    if (body.tenantId !== undefined && (typeof body.tenantId !== 'string' || !body.tenantId || body.tenantId.length > 128)) throw new HttpError(400, 'INVALID_TENANT', '请选择有效租户。')
    const { username, password } = credentials(body)
    const key = digest(JSON.stringify(['account', body.tenantId ?? null, username]))
    if (!await this.store.consumeLoginAttempt(key, Date.now(), this.config.loginWindowMs, this.config.loginAttempts)) throw new HttpError(429, 'RATE_LIMITED', '尝试过于频繁，请稍后重试。')
    const principal = await this.passwordOperation(async () => {
      const user = await this.store.findUser(username, body.tenantId)
      const matches = await verifyPassword(password, user?.passwordHash)
      if (!matches || !user || user.disabled || user.localLoginEnabled === false) throw new HttpError(401, 'INVALID_CREDENTIALS', body.tenantId === undefined ? '账号或密码错误。租户账号请先选择租户。' : '该租户下的账号或密码错误。')
      const principal = await this.store.getPrincipal(user.id, body.tenantId)
      if (!principal) throw new HttpError(401, 'INVALID_CREDENTIALS', '账号或密码错误。')
      return principal
    })
    await this.store.clearLoginAttempts(key)
    await this.issueSession(principal, response, this.token(request))
    json(response, 200, { user: principal, tenants: await this.store.listTenants(principal.userId) })
  }
  pageSecurity(response) {
    response.setHeader('content-security-policy', "default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; frame-ancestors 'none'; form-action 'self'")
  }
  async adminRequest(request, response, url, session) {
    if (session.principal.role !== 'superadmin') throw new HttpError(403, 'ADMIN_REQUIRED', '仅超级管理员可以管理用户。')
    if (url.pathname === '/admin/users' && request.method === 'GET') { this.pageSecurity(response); html(response, adminPage); return }
    if (url.pathname === '/admin/api/users' && request.method === 'GET') {
      const offset = Number(url.searchParams.get('offset') ?? 0)
      if (!Number.isSafeInteger(offset) || offset < 0) throw new HttpError(400, 'INVALID_PAGE', '页码无效。')
      json(response, 200, await this.store.listUsers(offset, 50)); return
    }
    if (url.pathname === '/admin/api/users' && request.method === 'POST') {
      const body = await readJson(request, 4096)
      onlyKeys(body, ['username', 'password'])
      const login = credentials(body)
      const user = await this.passwordOperation(async () => {
        try { return await this.enroll({ username: login.username, passwordHash: await hashPassword(login.password) }) }
        catch (error) { if (error instanceof StoreConflict) throw new HttpError(409, 'ACCOUNT_EXISTS', '该账号已存在。'); throw error }
      })
      json(response, 201, { user }); return
    }
    const match = url.pathname.match(/^\/admin\/api\/users\/([a-f0-9-]{36})\/(disabled|password)$/)
    if (match && request.method === 'POST') {
      const body = await readJson(request, 4096)
      let changes
      if (match[2] === 'disabled') {
        onlyKeys(body, ['disabled'])
        if (typeof body.disabled !== 'boolean') throw new HttpError(400, 'INVALID_STATUS', '用户状态无效。')
        changes = { disabled: body.disabled }
      } else {
        onlyKeys(body, ['password'])
        const valid = credentials({ username: session.principal.username, password: body.password })
        changes = { passwordHash: await this.passwordOperation(() => hashPassword(valid.password)) }
      }
      const update = await this.store.updateUser(match[1], changes)
      if (!update) throw new HttpError(404, 'USER_NOT_FOUND', '用户不存在。')
      for (const hash of update.revokedTokenHashes) this.revoke(hash)
      json(response, 200, { user: update.user }); return
    }
    throw new HttpError(404, 'NOT_FOUND', '资源不存在。')
  }
  async changePassword(request, response, session) {
    const body = await readJson(request, 4096)
    onlyKeys(body, ['currentPassword', 'password'])
    const next = credentials({ username: session.principal.username, password: body.password })
    const previous = credentials({ username: session.principal.username, password: body.currentPassword })
    const key = digest(`password:${session.principal.userId}`)
    if (!await this.store.consumeLoginAttempt(key, Date.now(), this.config.loginWindowMs, this.config.loginAttempts)) throw new HttpError(429, 'RATE_LIMITED', '尝试过于频繁，请稍后重试。')
    const update = await this.passwordOperation(async () => {
      const user = await this.store.getUser(session.principal.userId)
      if (!await verifyPassword(previous.password, user?.passwordHash)) throw new HttpError(403, 'INVALID_PASSWORD', '当前密码错误。')
      return this.store.changePassword(session.principal.userId, user.passwordHash, await hashPassword(next.password))
    })
    if (!update) throw new HttpError(409, 'ACCOUNT_CHANGED', '账号状态已变更，请重新登录。')
    await this.store.clearLoginAttempts(key)
    for (const hash of update.revokedTokenHashes) this.revoke(hash)
    response.setHeader('set-cookie', this.cookie('', 0))
    json(response, 200, { loggedOut: true })
  }
  /** Only shared browser metadata may use the original static fallback without a session. */
  async dispatch(request, response, nativeRequest, publicStaticRequest) {
    response.setHeader('cache-control', 'no-store')
    response.setHeader('x-content-type-options', 'nosniff')
    response.setHeader('referrer-policy', 'no-referrer')

    try {
      const external = Boolean(this.integration) && /^\/(?:openapi\/v1\/|embed\/|\.well-known\/gooci-jwks\.json(?:\?|$)|assets\/gooci-embed\.js(?:\?|$))/.test(request.url ?? '')
      const launch = request.method === 'GET' && /^\/gooci\/enter(?:\?|$)/.test(request.url ?? '')
      // Keep Host/path validation; only the exact handoff has its own cross-origin navigation policy.
      this.trust(request, false, external || launch)
      const url = new URL(request.url, this.origin)
      if (url.pathname === '/gooci/enter') {
        if (!launch) throw new HttpError(405, 'INVALID_METHOD', '无效的登录请求。')
        const { enter } = await import('./workbench.mjs')
        await enter(this, request, response, url)
        return
      }
      if (this.integration && await this.integration.handle(request, response, url)) return
      if (publicStaticRequest && ['GET', 'HEAD'].includes(request.method) && (publicMetadata.has(url.pathname) || !this.assets.has(url.pathname) && /^\/assets\/[A-Za-z0-9._-]+\.(?:js|css|woff2?|svg|png)$/.test(url.pathname))) {
        await publicStaticRequest(); return
      }
      if (['GET', 'HEAD'].includes(request.method) && this.assets.has(url.pathname)) {
        const [type, content] = this.assets.get(url.pathname)
        response.writeHead(200, { 'content-type': type.startsWith('text/') ? `${type}; charset=utf-8` : type }); response.end(request.method === 'HEAD' ? undefined : content); return
      }
      if (url.pathname === '/login' && request.method === 'GET') { this.pageSecurity(response); html(response, loginPage()); return }
      if (url.pathname === '/auth/register') throw new HttpError(403, 'REGISTRATION_DISABLED', '账号由管理员创建，不开放注册。')
      if (url.pathname === '/auth/login-tenants' && request.method === 'GET') { json(response, 200, { items: await this.store.listLoginTenants() }); return }
      if (request.method === 'POST' && url.pathname === '/auth/login') { await this.credentialRequest(request, response); return }
      const session = await this.authenticate(request)
      if (!session) {
        if (request.method === 'GET' && url.pathname === '/') { response.writeHead(303, { location: '/login' }); response.end(); return }
        throw new HttpError(401, 'LOGIN_REQUIRED', '请先登录。')
      }
      if (url.pathname === '/gooci/integrations' && request.method === 'POST' && this.integration && await this.integration.manage(request, response, url, session.principal)) return
      if (session.principal.integration) {
        if (url.pathname === '/auth/logout' && request.method === 'POST') { await this.integration.logout(session); json(response, 200, { loggedOut: true }); return }
        if (url.pathname === '/auth/tenants' && request.method === 'GET') { json(response, 200, { items: (await this.store.listTenants(session.principal.userId)).filter(row => row.tenantId === session.principal.tenantId) }); return }
        // Native UI boot reads its settings mirror. The personal settings provider
        // exposes only read-only UI preferences for integration principals.
        const describeSettings = request.method === 'POST' && url.pathname === '/api/settings/describe'
        if (/^\/(?:admin\/|auth\/(?:tenant|password)$|api\/settings\/)/.test(url.pathname) && !describeSettings) throw new HttpError(403, 'EMBED_SCOPE', '嵌入会话不能执行此操作。')
      }
      if (url.pathname === '/auth/me' && request.method === 'GET') { json(response, 200, { user: session.principal }); return }
      if (url.pathname === '/auth/tenants' && request.method === 'GET') { json(response, 200, { items: await this.store.listTenants(session.principal.userId) }); return }
      if (url.pathname === '/auth/tenant' && request.method === 'POST') {
        const body = await readJson(request, 4096); onlyKeys(body, ['tenantId'])
        if (typeof body.tenantId !== 'string') throw new HttpError(400, 'INVALID_TENANT', '租户无效。')
        const principal = await this.store.getPrincipal(session.principal.userId, body.tenantId)
        if (!principal) throw new HttpError(403, 'TENANT_FORBIDDEN', '没有此租户的成员权限。')
        await this.issueSession(principal, response, this.token(request))
        json(response, 200, { user: principal }); return
      }
      if (url.pathname === '/auth/logout' && request.method === 'POST') {
        await this.store.deleteSession(session.tokenHash)
        this.revoke(session.tokenHash)
        response.setHeader('set-cookie', this.cookie('', 0))
        json(response, 200, { loggedOut: true }); return
      }
      if (url.pathname === '/auth/password' && request.method === 'POST') { await this.changePassword(request, response, session); return }
      if (url.pathname.startsWith('/admin/')) { await this.adminRequest(request, response, url, session); return }
      for (const route of this.routes) {
        const match = route.method === request.method && url.pathname.match(route.pattern)
        if (match) { await route.handler({ request, response, url, principal: session.principal, match }); return }
      }
      if (url.pathname.startsWith('/auth/')) throw new HttpError(404, 'NOT_FOUND', '资源不存在。')
      if (session.principal.role !== 'superadmin' && !session.principal.tenantAdmin && /^\/api\/settings\/(update|replace|mutate|openSettingsDocument)$/.test(url.pathname)) throw new HttpError(403, 'SETTINGS_FORBIDDEN', '普通用户不能修改设置。')
      await nativeRequest(session)
    } catch (error) {
      if (error instanceof StoreProtected) error = new HttpError(403, 'ADMIN_PROTECTED', '超级管理员不能被停用或由用户管理重置密码，请使用修改自己的密码。')
      if (error instanceof StoreAccessError) error = new HttpError(error.status, error.code, error.message)
      if (response.headersSent) { response.destroy(); return }
      if (!(error instanceof HttpError)) this.logger.error('Gooci request failed', error)
      json(response, error instanceof HttpError ? error.status : 500, { error: error instanceof HttpError ? error.code : 'INTERNAL_ERROR', message: error instanceof HttpError ? error.message : '请求处理失败，请稍后重试。' })
    }
  }
  async close() {
    for (const entries of this.activeSessions.values()) for (const close of entries) close()
    await Promise.allSettled([...this.pending])
  }
}
