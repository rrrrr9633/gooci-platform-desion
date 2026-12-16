import { createHash, randomBytes, generateKeyPairSync, createPrivateKey, createPublicKey, sign, timingSafeEqual } from 'node:crypto'
import { readFile, writeFile, mkdir, lstat } from 'node:fs/promises'
import { join } from 'node:path'
import { HttpError, json, html, readJson, onlyKeys, positiveInteger } from '@gooci/dsh-auth-plugin/http'

const digest = value => createHash('sha256').update(value).digest('hex')
const random = () => randomBytes(32).toString('base64url')
const fail = (code, message, status = 400) => { throw new HttpError(status, code, message) }
const text = (value, max = 128) => typeof value === 'string' && value.length > 0 && value.length <= max && !/[\u0000-\u001f]/.test(value)
const origin = value => {
  try { const u = new URL(value); return u.origin === value && !u.username && !u.password && !u.hostname.includes('*') && ['https:', 'http:'].includes(u.protocol) } catch { return false }
}
const escaped = value => JSON.stringify(value).replaceAll('<', '\\u003c')

/** Server-to-server credentials authorize only the configured external identity source. */
export class IntegrationService {
  constructor(ctx, config, key, browser, browserUi, browserCrypto, browserSha256) {
    this.ctx = ctx; this.store = ctx.goociStore; this.repository = this.store.integrations; this.auth = ctx.goociAuth
    this.key = key; this.publicKey = createPublicKey(key).export({ format: 'jwk' }); this.kid = digest(JSON.stringify(this.publicKey)).slice(0, 24)
    this.browser = browser; this.browserUi = browserUi; this.wsTickets = new Map()
    this.browserCrypto = browserCrypto; this.browserSha256 = browserSha256
    this.sessionTtlMs = positiveInteger(config.sessionTtlMs, 600000, 'embed sessionTtlMs', 3600000)
  }
  static async open(ctx, config) {
    const dir = join(ctx.profileContext.home, 'gooci'); await mkdir(dir, { recursive: true, mode: 0o700 })
    const path = join(dir, 'integration-signing.pem')
    try { await writeFile(path, generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey.export({ type: 'pkcs8', format: 'pem' }), { flag: 'wx', mode: 0o600 }) }
    catch (error) { if (error.code !== 'EEXIST') throw error }
    const info = await lstat(path)
    if (!info.isFile() || info.isSymbolicLink() || info.nlink !== 1 || info.mode & 0o077) throw new Error('Integration signing key must be a private regular file')
    return new IntegrationService(ctx, config, createPrivateKey(await readFile(path)),
      await readFile(new URL('./embed.js', import.meta.url), 'utf8'), await readFile(new URL('./embed-ui.js', import.meta.url), 'utf8'),
      await readFile(new URL('./embed-crypto.js', import.meta.url), 'utf8'), await readFile(new URL('./vendor/sha256.js', import.meta.url), 'utf8'))
  }
  close() { this.wsTickets.clear() }
  register() {
    const routes = [
      this.auth.route('GET', /^\/gooci\/integrations$/, async ({ principal, url, response }) => json(response, 200, { items: await this.repository.list(principal, url.searchParams.get('tenantId')) })),
      this.auth.route('POST', /^\/gooci\/integrations\/secret$/, async ({ principal, request, response }) => {
        if (principal.role !== 'superadmin' || principal.integration) fail('ADMIN_REQUIRED', '仅超级管理员可以查看接入密钥。', 403)
        const body = await readJson(request, 1024); onlyKeys(body, ['clientId'])
        if (!text(body.clientId)) fail('INVALID_REQUEST', '应用 ID 无效。')
        const encrypted = await this.repository.secret(principal, body.clientId)
        const value = JSON.parse(this.ctx.goociAccessControl.decrypt(encrypted))
        if (value.clientId !== body.clientId || digest(value.secret) !== await this.repository.credential(body.clientId)) fail('SECRET_UNAVAILABLE', '密钥记录校验失败，请更新密钥。', 409)
        response.setHeader('cache-control', 'no-store')
        json(response, 200, { clientId: body.clientId, clientSecret: value.secret })
      }),
    ]
    return () => { for (const dispose of routes) dispose() }
  }
  async manage(request, response, url, principal) {
    if (principal.role !== 'superadmin' || principal.integration) fail('ADMIN_REQUIRED', '仅超级管理员可以管理接入应用。', 403)
    if (request.method !== 'POST' || url.pathname !== '/gooci/integrations') return false
    const body = await readJson(request, 16384)
    onlyKeys(body, ['clientId', 'create', 'tenantId', 'name', 'identitySource', 'externalTenant', 'origins', 'defaultRoles', 'solutions', 'autoProvision', 'disabled', 'rotateSecret'])
    if (![body.tenantId, body.name, body.identitySource, body.externalTenant].every(v => text(v))) fail('INVALID_REQUEST', '请填写名称、租户和身份源。')
    for (const key of ['origins', 'defaultRoles', 'solutions']) if (!Array.isArray(body[key]) || body[key].length > 100 || body[key].some(v => !text(v, 512)) || new Set(body[key]).size !== body[key].length) fail('INVALID_REQUEST', '接入配置列表无效。')
    if (!body.origins.length || !body.origins.every(origin)) fail('INVALID_ORIGIN', '仅允许精确 HTTP 或 HTTPS 来源，不得包含路径、通配符或用户凭据。')
    if (typeof body.autoProvision !== 'boolean' || typeof body.disabled !== 'boolean' || body.rotateSecret !== undefined && typeof body.rotateSecret !== 'boolean') fail('INVALID_REQUEST', '接入状态无效。')
    if (!text(body.clientId) || !/^[A-Za-z0-9][A-Za-z0-9_-]*$/.test(body.clientId)) fail('INVALID_CLIENT_ID', '请填写 Client ID，使用字母、数字、下划线或连字符，并以字母或数字开头。')
    if (body.create !== undefined && typeof body.create !== 'boolean') fail('INVALID_REQUEST', '新建标识无效。')
    const secret = body.create || body.rotateSecret ? random() : undefined
    const result = await this.repository.save(principal, body, secret ? { hash: digest(secret), encrypted: this.encryptSecret(body.clientId, secret) } : undefined)
    this.ctx.goociAccessControl.changed()
    response.setHeader('cache-control', 'no-store')
    json(response, 200, { ...result, ...(secret ? { clientSecret: secret } : {}) }); return true
  }
  encryptSecret(clientId, secret) { return this.ctx.goociAccessControl.encrypt(JSON.stringify({ clientId, secret })) }
  async client(request) {
    const header = request.headers.authorization
    const key = digest('integration-ip:' + (request.socket.remoteAddress ?? 'unknown'))
    if (!await this.store.consumeLoginAttempt(key, Date.now(), 60000, 120)) fail('RATE_LIMITED', '接入请求过于频繁。', 429)
    if (!header?.startsWith('Basic ') || header.length > 1024) fail('INVALID_CLIENT', '接入凭据无效。', 401)
    const decoded = Buffer.from(header.slice(6), 'base64').toString('utf8'), split = decoded.indexOf(':')
    const id = decoded.slice(0, split), secret = decoded.slice(split + 1), stored = await this.repository.credential(id)
    const actual = Buffer.from(digest(secret)), expected = Buffer.from(stored ?? '0'.repeat(64))
    if (split < 1 || !stored || actual.length !== expected.length || !timingSafeEqual(actual, expected)) fail('INVALID_CLIENT', '接入凭据无效。', 401)
    const client = await this.repository.get(id)
    if (client.disabled) fail('INTEGRATION_DISABLED', '接入应用已停用。', 403)
    return client
  }
  async handle(request, response, url) {
    const p = url.pathname
    if (p === '/.well-known/gooci-jwks.json' && request.method === 'GET') { json(response, 200, { keys: [{ ...this.publicKey, kid: this.kid, alg: 'RS256', use: 'sig' }] }); return true }
    if (p.startsWith('/openapi/v1/')) {
      if (this.ctx.get('goociTenancy')?.runtimeMode !== 'single') fail('SINGLE_MODE_REQUIRED', '第三方接入需要单进程运行模式。', 503)
      if (request.method !== 'POST') fail('NOT_FOUND', '接口不存在。', 404)
      const client = await this.client(request), body = await readJson(request, 8192)
      if (p === '/openapi/v1/embed/tickets') {
        onlyKeys(body, ['user', 'external_tenant', 'parent_origin', 'external_session_id', 'embed_nonce', 'code_challenge', 'code_challenge_method'])
        if (!body.user || typeof body.user !== 'object') fail('INVALID_REQUEST', '缺少用户身份。')
        onlyKeys(body.user, ['subject', 'login_name', 'display_name'])
        if (!text(body.user.subject) || !text(body.user.display_name, 128)) fail('INVALID_USER', '用户标识或显示名称无效。')
        // Upstream identities may have short names (for example AIOS "dw").
        // They authenticate through the trusted subject, not a local password.
        if (typeof body.user.login_name !== 'string' || !/^[a-zA-Z0-9_.@-]{1,64}$/.test(body.user.login_name)) fail('INVALID_USER', '第三方登录名需为 1–64 位字母、数字或 _.@-。')
        if (body.external_tenant !== client.externalTenant) fail('TENANT_SCOPE', '第三方租户与接入应用不匹配。', 403)
        if (!client.origins.includes(body.parent_origin)) fail('INVALID_ORIGIN', '父页面来源未获授权。', 403)
        if (!/^[A-Za-z0-9_-]{43}$/.test(body.code_challenge ?? '') || body.code_challenge_method !== 'S256' || !/^[A-Za-z0-9_-]{22,128}$/.test(body.embed_nonce ?? '') || !text(body.external_session_id, 256)) fail('INVALID_REQUEST', '握手参数无效。')
        body.user.login_name = body.user.login_name.toLowerCase()
        const ticket = random(); await this.repository.ticket(digest(ticket), client, body, Date.now() + 60000)
        json(response, 200, { ticket, expires_in: 60 }); return true
      }
      if (p === '/openapi/v1/sessions/revoke') {
        onlyKeys(body, ['subject', 'external_session_id'])
        if (Boolean(body.subject) === Boolean(body.external_session_id) || !text(body.subject ?? body.external_session_id, 256)) fail('INVALID_REQUEST', '请指定用户或上游会话。')
        await this.repository.revoke(client.clientId, { subject: body.subject, externalSession: body.external_session_id }); json(response, 200, { revoked: true }); return true
      }
      if (p === '/openapi/v1/users/status') {
        onlyKeys(body, ['subject', 'disabled'])
        if (!text(body.subject) || typeof body.disabled !== 'boolean') fail('INVALID_REQUEST', '用户状态参数无效。')
        await this.repository.status(client.clientId, body.subject, body.disabled); json(response, 200, { updated: true }); return true
      }
      fail('NOT_FOUND', '接口不存在。', 404)
    }
    if (p.startsWith('/embed/')) {
      if (request.method !== 'GET') fail('NOT_FOUND', '页面不存在。', 404)
      const client = await this.repository.get(p.slice('/embed/'.length)), parentOrigin = url.searchParams.get('parent_origin')
      if (!client || client.disabled || !client.origins.includes(parentOrigin)) fail('INVALID_ORIGIN', '接入应用或嵌入来源不可用。', 403)
      response.setHeader('content-security-policy', `default-src 'self'; script-src 'self' blob: 'unsafe-inline' 'unsafe-eval'; style-src 'self' blob: 'unsafe-inline'; img-src 'self' blob: data:; font-src 'self' data:; connect-src 'self' ws: wss:; worker-src 'self' blob:; frame-src 'self' blob:; object-src 'none'; base-uri 'self'; frame-ancestors ${client.origins.join(' ')}; form-action 'self'`)
      html(response, `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><base href="/"><title>AI 助手</title></head><body><p id="embed-status" role="status">正在连接 AI 助手…</p><script>window.__GOOCI_EMBED_CONFIG__=${escaped({ clientId: client.clientId, parentOrigin })}</script><script src="/assets/gooci-embed.js"></script></body></html>`); return true
    }
    if (p === '/assets/gooci-embed.js' && request.method === 'GET') { response.setHeader('content-type', 'text/javascript; charset=utf-8'); response.end(this.browser); return true }
    if (p === '/assets/gooci-embed-ui.js' && request.method === 'GET') { response.setHeader('content-type', 'text/javascript; charset=utf-8'); response.end(this.browserUi); return true }
    if (p === '/assets/gooci-embed-crypto.js' && request.method === 'GET') { response.setHeader('content-type', 'text/javascript; charset=utf-8'); response.end(this.browserCrypto); return true }
    if (p === '/assets/vendor/sha256.js' && request.method === 'GET') { response.setHeader('content-type', 'text/javascript; charset=utf-8'); response.end(this.browserSha256); return true }
    if (!p.startsWith('/embed-api/v1/')) return false
    this.auth.trust(request)
    if (p === '/embed-api/v1/session/exchange' && request.method === 'POST') {
      const body = await readJson(request, 4096); onlyKeys(body, ['ticket', 'code_verifier', 'embed_nonce'])
      if (!/^[A-Za-z0-9_-]{43}$/.test(body.ticket ?? '') || !/^[A-Za-z0-9_-]{43,128}$/.test(body.code_verifier ?? '') || !text(body.embed_nonce)) fail('INVALID_TICKET', '登录票据无效。', 401)
      const token = random(), now = Date.now()
      const result = await this.repository.exchange(digest(body.ticket), createHash('sha256').update(body.code_verifier).digest('base64url'), body.embed_nonce, { tokenHash: digest(token), createdAt: now, expiresAt: now + this.sessionTtlMs })
      const session = await this.store.getSession(digest(token), now)
      json(response, 200, { access_token: token, token_type: 'Bearer', expires_in: this.sessionTtlMs / 1000, created: result.created, user: session.principal }); return true
    }
    const session = await this.auth.authenticate(request)
    if (!session?.principal.integration) fail('LOGIN_REQUIRED', '请从业务系统重新进入。', 401)
    if (p === '/embed-api/v1/me' && request.method === 'GET') { json(response, 200, { user: session.principal }); return true }
    if (p === '/embed-api/v1/session/logout' && request.method === 'POST') { await this.logout(session); json(response, 200, { loggedOut: true }); return true }
    if (p === '/embed-api/v1/ws-ticket' && request.method === 'POST') {
      for (const [key, value] of this.wsTickets) if (value.expires < Date.now()) this.wsTickets.delete(key)
      if (this.wsTickets.size > 4096) fail('BUSY', '连接请求过多，请稍后重试。', 429)
      const ticket = random(); this.wsTickets.set(digest(ticket), { hash: session.tokenHash, expires: Date.now() + 15000 })
      json(response, 200, { ticket }); return true
    }
    fail('NOT_FOUND', '接口不存在。', 404)
  }
  async upgrade(request) {
    const url = new URL(request.url, this.auth.origin), value = url.searchParams.get('gooci_ws')
    if (!value) return undefined
    const ticket = this.wsTickets.get(digest(value)); this.wsTickets.delete(digest(value))
    url.searchParams.delete('gooci_ws'); request.url = url.pathname + url.search
    if (!ticket || ticket.expires < Date.now()) return null
    return await this.store.getSession(ticket.hash, Date.now()) ?? null
  }
  async logout(session) { await this.repository.revoke(session.principal.integration.clientId, { subject: session.principal.integration.subject }); this.auth.revoke(session.tokenHash) }
  async mcpToken(principal, audience, resourceId) {
    const client = this.repository.active(principal), snapshot = await this.store.accessSnapshot(principal)
    const permitted = snapshot.solutions.some(row => row.available && row.manifest.mcps.includes(resourceId))
    if (!permitted) fail('MCP_FORBIDDEN', '此接入应用无权使用该 MCP。', 403)
    const now = Math.floor(Date.now() / 1000)
    const payload = { iss: this.auth.origin, aud: audience, sub: principal.integration.subject, tenant_id: client.externalTenant,
      dsh_tenant_id: principal.tenantId, dsh_user_id: principal.userId, client_id: client.clientId, identity_source: client.identitySource,
      iat: now, exp: now + 60, jti: random(), scope: 'mcp:invoke' }
    const value = [Buffer.from(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid: this.kid })).toString('base64url'), Buffer.from(JSON.stringify(payload)).toString('base64url')].join('.')
    return value + '.' + sign('RSA-SHA256', Buffer.from(value), this.key).toString('base64url')
  }
}
