import { randomUUID } from 'node:crypto'
import { StoreAccessError } from '@gooci/dsh-storage'

const fail = (code, message, status = 403) => { throw new StoreAccessError(code, message, status) }
const decode = row => row && { clientId: row.id, tenantId: row.tenant_id, name: row.name, identitySource: row.identity_source,
  externalTenant: row.external_tenant, origins: JSON.parse(row.origins), defaultRoles: JSON.parse(row.default_roles),
  solutions: JSON.parse(row.solutions), autoProvision: Boolean(row.auto_provision), disabled: Boolean(row.disabled), revision: row.revision }

export function initializeIntegrations(db) {
  db.exec(`
    ALTER TABLE users ADD COLUMN local_login_enabled INTEGER NOT NULL DEFAULT 1;
    CREATE TABLE integration_clients (
      id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), name TEXT NOT NULL,
      identity_source TEXT NOT NULL, external_tenant TEXT NOT NULL, secret_hash TEXT NOT NULL, secret_encrypted TEXT NOT NULL,
      origins TEXT NOT NULL, default_roles TEXT NOT NULL, solutions TEXT NOT NULL,
      auto_provision INTEGER NOT NULL DEFAULT 1, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1);
    CREATE UNIQUE INDEX integration_client_id_unique ON integration_clients(id COLLATE NOCASE);
    CREATE TABLE external_identities (
      tenant_id TEXT NOT NULL, source TEXT NOT NULL, subject TEXT NOT NULL, user_id TEXT NOT NULL,
      display_name TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0,
      PRIMARY KEY(tenant_id,source,subject), UNIQUE(tenant_id,source,user_id),
      FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id));
    CREATE TABLE integration_tickets (hash TEXT PRIMARY KEY, client_id TEXT NOT NULL REFERENCES integration_clients(id),
      revision INTEGER NOT NULL, payload TEXT NOT NULL, expires_at INTEGER NOT NULL);
    CREATE TABLE integration_sessions (token_hash TEXT PRIMARY KEY REFERENCES sessions(token_hash) ON DELETE CASCADE,
      client_id TEXT NOT NULL REFERENCES integration_clients(id), subject TEXT NOT NULL, external_session TEXT NOT NULL);
    CREATE INDEX integration_sessions_client ON integration_sessions(client_id,subject);
    CREATE TABLE integration_native_bindings (client_id TEXT NOT NULL REFERENCES integration_clients(id), tenant_id TEXT NOT NULL,
      user_id TEXT NOT NULL, session_id TEXT NOT NULL, version_id TEXT NOT NULL REFERENCES solution_versions(id),
      PRIMARY KEY(client_id,tenant_id,user_id,session_id), FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id));
    PRAGMA user_version = 12;
  `)
}

/** All enrollment and ticket consumption happen in the provider's synchronous transaction. */
export class IntegrationStore {
  constructor(store) { this.store = store; this.db = store.db }
  async list(principal, tenantId) { this.store.platform(principal); this.store.tenant(tenantId); return this.db.prepare('SELECT * FROM integration_clients WHERE tenant_id=? ORDER BY name,id').all(tenantId).map(decode) }
  async get(id) { return decode(this.db.prepare('SELECT * FROM integration_clients WHERE id=?').get(id)) }
  async credential(id) { const row = this.db.prepare('SELECT secret_hash FROM integration_clients WHERE id=?').get(id); return row?.secret_hash }
  async secret(principal, id) {
    this.store.platform(principal)
    const row = this.db.prepare('SELECT tenant_id,secret_encrypted FROM integration_clients WHERE id=?').get(id)
    if (!row) fail('NOT_FOUND', '接入应用不存在。', 404)
    this.audit(row.tenant_id, principal.userId, 'integration.secret.viewed', id)
    return row.secret_encrypted
  }
  audit(tenant, actor, action, target) { this.db.prepare('INSERT INTO audit_logs(tenant_id,actor_id,action,target,details,created_at) VALUES (?,?,?,?,?,?)').run(tenant, actor, action, target, '{}', Date.now()) }
  async save(principal, input, secret) {
    return this.store.transaction(() => {
      this.store.platform(principal); this.store.tenant(input.tenantId)
      if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$/.test(input.clientId ?? '')) fail('INVALID_CLIENT_ID', 'Client ID 需为 1–128 位字母、数字、下划线或连字符，并以字母或数字开头。', 400)
      const old = this.db.prepare('SELECT * FROM integration_clients WHERE id=? COLLATE NOCASE').get(input.clientId)
      if (input.create && old) fail('CLIENT_ID_EXISTS', 'Client ID 已被使用，请填写其他 ID。', 409)
      if (!input.create && (!old || old.id !== input.clientId || old.tenant_id !== input.tenantId)) fail('NOT_FOUND', '接入应用不存在。', 404)
      if (input.create && (!secret?.hash || !secret?.encrypted)) fail('INVALID_REQUEST', '新建应用必须生成密钥。', 400)
      for (const id of input.defaultRoles) if (this.store.roleIn(input.tenantId, id).builtin === 'admin') fail('ADMIN_PROTECTED', '自动注册不能分配管理员角色。')
      for (const id of input.solutions) if (!this.db.prepare('SELECT 1 FROM tenant_solutions WHERE tenant_id=? AND version_id=?').get(input.tenantId, id)) fail('SOLUTION_FORBIDDEN', '接入方案必须已交付给该租户。')
      const id = input.clientId
      if (old && (old.identity_source !== input.identitySource || old.external_tenant !== input.externalTenant)) fail('IDENTITY_SOURCE_LOCKED', '身份源和外部租户不能变更，请新建接入应用。', 409)
      this.db.prepare(`INSERT INTO integration_clients(id,tenant_id,name,identity_source,external_tenant,secret_hash,secret_encrypted,origins,default_roles,solutions,auto_provision,disabled)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,secret_hash=excluded.secret_hash,secret_encrypted=excluded.secret_encrypted,origins=excluded.origins,
        default_roles=excluded.default_roles,solutions=excluded.solutions,auto_provision=excluded.auto_provision,disabled=excluded.disabled,revision=revision+1`)
        .run(id, input.tenantId, input.name, input.identitySource, input.externalTenant, secret?.hash ?? old.secret_hash, secret?.encrypted ?? old.secret_encrypted, JSON.stringify(input.origins), JSON.stringify(input.defaultRoles), JSON.stringify(input.solutions), Number(input.autoProvision), Number(input.disabled))
      this.db.prepare('DELETE FROM integration_tickets WHERE client_id=?').run(id)
      // Configuration changes revoke embedded sessions, including existing sockets and background execution.
      this.db.prepare('DELETE FROM sessions WHERE token_hash IN (SELECT token_hash FROM integration_sessions WHERE client_id=?)').run(id)
      this.store.bump(input.tenantId); this.audit(input.tenantId, principal.userId, 'integration.saved', id)
      return decode(this.db.prepare('SELECT * FROM integration_clients WHERE id=?').get(id))
    })
  }
  async ticket(hash, client, payload, expiresAt) {
    this.db.prepare('DELETE FROM integration_tickets WHERE expires_at<=?').run(Date.now())
    if (this.db.prepare('SELECT COUNT(*) AS count FROM integration_tickets WHERE client_id=?').get(client.clientId).count >= 1000) fail('RATE_LIMITED', '应用待使用票据过多，请稍后重试。', 429)
    this.db.prepare('INSERT INTO integration_tickets VALUES (?,?,?,?,?)').run(hash, client.clientId, client.revision, JSON.stringify(payload), expiresAt)
  }
  async exchange(hash, challenge, nonce, session) {
    return this.store.transaction(() => {
      const row = this.db.prepare('SELECT * FROM integration_tickets WHERE hash=? AND expires_at>?').get(hash, Date.now())
      if (!row) fail('INVALID_TICKET', '登录票据已失效，请重新进入。', 401)
      const client = decode(this.db.prepare('SELECT * FROM integration_clients WHERE id=?').get(row.client_id)), payload = JSON.parse(row.payload)
      if (client.disabled || client.revision !== row.revision || payload.code_challenge !== challenge || payload.embed_nonce !== nonce) fail('INVALID_TICKET', '登录票据校验失败。', 401)
      if (!this.db.prepare('SELECT id FROM tenants WHERE id=? AND disabled=0').get(client.tenantId)) fail('TENANT_DISABLED', '租户已停用。')
      let identity = this.db.prepare('SELECT * FROM external_identities WHERE tenant_id=? AND source=? AND subject=?').get(client.tenantId, client.identitySource, payload.user.subject)
      let created = false
      if (!identity) {
        if (!client.autoProvision) fail('REGISTRATION_DISABLED', '接入应用未开放自动注册。')
        if (this.db.prepare('SELECT 1 FROM memberships WHERE tenant_id=? AND login_name=?').get(client.tenantId, payload.user.login_name)) fail('IDENTITY_CONFLICT', '该租户已有同名账号，请管理员核对身份，不能自动接管。', 409)
        const userId = randomUUID()
        this.db.prepare("INSERT INTO users(id,username,password_hash,disabled,created_at,role,local_login_enabled) VALUES (?,?,'!external',0,?,'user',0)").run(userId, payload.user.login_name, Date.now())
        this.db.prepare("INSERT INTO memberships(user_id,tenant_id,role,login_name) VALUES (?,?,'member',?)").run(userId, client.tenantId, payload.user.login_name)
        for (const role of client.defaultRoles) {
          if (this.store.roleIn(client.tenantId, role).builtin === 'admin') fail('ADMIN_PROTECTED', '自动注册角色无效。')
          this.db.prepare('INSERT INTO member_roles VALUES (?,?,?)').run(client.tenantId, userId, role)
        }
        this.db.prepare('INSERT INTO external_identities VALUES (?,?,?,?,?,0)').run(client.tenantId, client.identitySource, payload.user.subject, userId, payload.user.display_name)
        identity = { user_id: userId, disabled: 0 }; created = true
        this.store.bump(client.tenantId); this.audit(client.tenantId, userId, 'integration.enrolled', client.clientId)
      }
      const user = this.db.prepare('SELECT u.*,m.disabled AS member_disabled FROM users u JOIN memberships m ON m.user_id=u.id WHERE u.id=? AND m.tenant_id=?').get(identity.user_id, client.tenantId)
      if (identity.disabled || !user || user.disabled || user.member_disabled || user.role !== 'user') fail('USER_DISABLED', '外部身份或租户成员不可用。')
      this.db.prepare('DELETE FROM integration_tickets WHERE hash=?').run(hash)
      this.db.prepare('INSERT INTO sessions VALUES (?,?,?,?,?)').run(session.tokenHash, user.id, client.tenantId, session.expiresAt, session.createdAt)
      this.db.prepare('INSERT INTO integration_sessions VALUES (?,?,?,?)').run(session.tokenHash, client.clientId, payload.user.subject, payload.external_session_id)
      this.audit(client.tenantId, user.id, 'integration.login', client.clientId)
      return { created, userId: user.id }
    })
  }
  session(hash) {
    const row = this.db.prepare(`SELECT s.subject,s.external_session,c.* FROM integration_sessions s JOIN integration_clients c ON c.id=s.client_id WHERE s.token_hash=?`).get(hash)
    if (!row) return undefined
    const identity = this.db.prepare('SELECT disabled FROM external_identities WHERE tenant_id=? AND source=? AND subject=?').get(row.tenant_id, row.identity_source, row.subject)
    if (row.disabled || !identity || identity.disabled) return null
    return { clientId: row.id, subject: row.subject, externalTenant: row.external_tenant, identitySource: row.identity_source }
  }
  active(principal) {
    const id = principal.integration?.clientId
    const client = decode(this.db.prepare('SELECT * FROM integration_clients WHERE id=?').get(id))
    if (!client || client.disabled || client.tenantId !== principal.tenantId) fail('INTEGRATION_DISABLED', '接入应用已停用。')
    const row = this.db.prepare(`SELECT s.token_hash FROM sessions s JOIN integration_sessions i ON i.token_hash=s.token_hash
      WHERE i.client_id=? AND s.user_id=? AND s.tenant_id=? AND s.expires_at>? LIMIT 1`).get(id, principal.userId, principal.tenantId, Date.now())
    if (!row || !this.session(row.token_hash)) fail('LOGIN_REQUIRED', '第三方登录已失效，请重新进入。', 401)
    return client
  }
  async revoke(clientId, { subject, externalSession }) {
    const client = await this.get(clientId)
    this.db.prepare(`DELETE FROM sessions WHERE token_hash IN (SELECT token_hash FROM integration_sessions WHERE client_id=? AND ${subject ? 'subject' : 'external_session'}=?)`).run(clientId, subject ?? externalSession)
    this.audit(client.tenantId, null, 'integration.sessions.revoked', clientId)
  }
  async status(clientId, subject, disabled) {
    const client = await this.get(clientId)
    this.store.transaction(() => {
      const result = this.db.prepare('UPDATE external_identities SET disabled=? WHERE tenant_id=? AND source=? AND subject=?').run(Number(disabled), client.tenantId, client.identitySource, subject)
      if (!result.changes) fail('NOT_FOUND', '外部身份不存在。', 404)
      if (disabled) this.db.prepare(`DELETE FROM sessions WHERE token_hash IN (SELECT s.token_hash FROM integration_sessions s JOIN integration_clients c ON c.id=s.client_id WHERE c.tenant_id=? AND c.identity_source=? AND s.subject=?)`).run(client.tenantId, client.identitySource, subject)
      this.audit(client.tenantId, null, 'integration.identity.status', clientId)
    })
  }
}
