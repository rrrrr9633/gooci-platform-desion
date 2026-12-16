import { DatabaseSync } from 'node:sqlite'
import { mkdir, chmod } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { StoreConflict, StoreProtected, StoreAccessError } from '@gooci/dsh-storage'
import { RbacStore, migrateRbac, initializeTenant, grantNative } from './rbac.mjs'
import { migrateTenantLogins } from './tenant-logins.mjs'
import { migrateResourceDescriptions } from './resource-descriptions.mjs'
import { AnalyticsStore, migrateAnalytics, migratePrivateSources } from './analytics.mjs'
import { IntegrationStore, initializeIntegrations } from './integrations.mjs'

/** SQLite implementation; synchronous transactions never span asynchronous callbacks. */
export class SqliteStore extends RbacStore {
  version = 8
  constructor(db) { super(); this.db = db; this.analytics = new AnalyticsStore(this); this.integrations = new IntegrationStore(this) }

  static async open(filename) {
    if (filename !== ':memory:') {
      filename = resolve(filename)
      await mkdir(dirname(filename), { recursive: true, mode: 0o700 })
    }
    const db = new DatabaseSync(filename)
    try {
      if (filename !== ':memory:') await chmod(filename, 0o600)
      // Rebuilding users removes its old global UNIQUE(username). Check every
      // reference before committing, then enforce foreign keys for all live work.
      db.exec('PRAGMA foreign_keys = OFF; PRAGMA busy_timeout = 5000; PRAGMA journal_mode = WAL;')
      db.exec('BEGIN IMMEDIATE')
      try {
        const version = db.prepare('PRAGMA user_version').get().user_version
        if (version > 12 || version === 10 || version === 11) throw new Error(`Unsupported Gooci database schema ${version}`)
        if (version === 0) db.exec(`
          CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, password_hash TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL);
          CREATE TABLE tenants (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL);
          CREATE TABLE memberships (user_id TEXT NOT NULL REFERENCES users(id), tenant_id TEXT NOT NULL REFERENCES tenants(id), role TEXT NOT NULL, PRIMARY KEY(user_id, tenant_id));
          CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, tenant_id TEXT NOT NULL, expires_at INTEGER NOT NULL, created_at INTEGER NOT NULL, FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id) ON DELETE CASCADE);
          CREATE INDEX sessions_expiry ON sessions(expires_at);
          CREATE TABLE login_attempts (key TEXT PRIMARY KEY, window_start INTEGER NOT NULL, attempts INTEGER NOT NULL);
        `)
        // v1's standalone workspace table is retained if present, but is no longer used.
        if (version < 3) db.exec("ALTER TABLE users ADD COLUMN role TEXT NOT NULL DEFAULT 'user' CHECK(role IN ('user','superadmin')); CREATE UNIQUE INDEX users_single_superadmin ON users(role) WHERE role = 'superadmin'; PRAGMA user_version = 3;")
        if (version < 4) migrateRbac(db)
        if (version < 5) migrateTenantLogins(db)
        if (version < 6) db.exec(`
          CREATE TABLE mcp_connections (resource_id TEXT PRIMARY KEY REFERENCES resources(id), tenant_id TEXT REFERENCES tenants(id), headers TEXT);
          PRAGMA user_version = 6;
        `)
        if (version < 7) migrateResourceDescriptions(db)
        if (version < 8) migrateAnalytics(db)
        if (version < 9) migratePrivateSources(db)
        if (version < 12) initializeIntegrations(db)
        if (db.prepare('PRAGMA foreign_key_check').all().length) throw new Error('Gooci database contains invalid references')
        db.exec('COMMIT')
      } catch (error) { db.exec('ROLLBACK'); throw error }
      db.exec('PRAGMA foreign_keys = ON')
      return new SqliteStore(db)
    } catch (error) { db.close(); throw error }
  }

  transaction(fn) {
    this.db.exec('BEGIN IMMEDIATE')
    try { const result = fn(); this.db.exec('COMMIT'); return result }
    catch (error) {
      this.db.exec('ROLLBACK')
      if (error.errcode === 2067 || error.errcode === 1555) throw new StoreConflict()
      throw error
    }
  }
  insertAccount({ user, tenant }, role) {
    this.db.prepare('INSERT INTO users (id, username, password_hash, disabled, created_at, role) VALUES (?, ?, ?, ?, ?, ?)').run(user.id, user.username, user.passwordHash, Number(user.disabled), user.createdAt, role)
    const created = this.db.prepare('INSERT INTO tenants(id,name,created_at,legacy_owner) VALUES (?,?,?,?) ON CONFLICT(id) DO NOTHING').run(tenant.id, tenant.name, tenant.createdAt, user.id)
    initializeTenant(this.db, tenant.id)
    if (created.changes) grantNative(this.db, tenant.id)
    this.db.prepare('INSERT INTO memberships(user_id,tenant_id,role,legacy_runtime,login_name) VALUES (?, ?, ?, 1, ?)').run(user.id, tenant.id, 'member', user.username)
    this.db.prepare('INSERT INTO member_roles VALUES (?,?,?)').run(tenant.id, user.id, `${tenant.id}:member`)
  }
  async bootstrapAdmin(seed) {
    return this.transaction(() => {
      if (this.db.prepare("SELECT id FROM users WHERE role = 'superadmin'").get()) return false
      this.insertAccount(seed, 'superadmin')
      return true
    })
  }
  async getSuperAdmin() {
    const row = this.db.prepare("SELECT * FROM users WHERE role = 'superadmin'").get()
    return this.userFrom(row)
  }
  async createAccount(seed) {
    if (seed.user.role && seed.user.role !== 'user') throw new StoreProtected()
    this.transaction(() => this.insertAccount(seed, 'user'))
  }
  userFrom(row) {
    return row && { id: row.id, username: row.username, passwordHash: row.password_hash, localLoginEnabled: Boolean(row.local_login_enabled), disabled: Boolean(row.disabled), createdAt: row.created_at, role: row.role }
  }
  summary(row) {
    return row && { userId: row.id, username: row.username, role: row.role, disabled: Boolean(row.disabled), createdAt: row.created_at, tenantId: row.tenant_id, organization: row.organization }
  }
  summaryQuery() {
    return 'SELECT u.id, u.username, u.role, u.disabled, u.created_at, t.id AS tenant_id, t.name AS organization FROM users u JOIN memberships m ON m.user_id = u.id JOIN tenants t ON t.id = m.tenant_id WHERE m.tenant_id = (SELECT MIN(tenant_id) FROM memberships WHERE user_id = u.id)'
  }
  async listUsers(offset = 0, limit = 50) {
    if (!Number.isSafeInteger(offset) || offset < 0 || !Number.isSafeInteger(limit) || limit < 1 || limit > 100) throw new Error('Invalid user list bounds')
    return { items: this.db.prepare(this.summaryQuery() + ' ORDER BY u.created_at, u.id LIMIT ? OFFSET ?').all(limit, offset).map(row => this.summary(row)), total: this.db.prepare('SELECT COUNT(*) AS total FROM users').get().total }
  }
  finishUpdate(userId, revoke) {
    const revokedTokenHashes = revoke ? this.db.prepare('SELECT token_hash FROM sessions WHERE user_id = ?').all(userId).map(row => row.token_hash) : []
    if (revoke) this.db.prepare('DELETE FROM sessions WHERE user_id = ?').run(userId)
    return { user: this.summary(this.db.prepare(this.summaryQuery() + ' AND u.id = ?').get(userId)), revokedTokenHashes }
  }
  async updateUser(userId, changes) {
    return this.transaction(() => {
      const row = this.db.prepare('SELECT role FROM users WHERE id = ?').get(userId)
      if (!row) return undefined
      if (row.role === 'superadmin') throw new StoreProtected()
      if (changes.disabled === true) {
        const adminTenants = this.db.prepare("SELECT DISTINCT mr.tenant_id FROM member_roles mr JOIN roles r ON r.tenant_id=mr.tenant_id AND r.id=mr.role_id WHERE mr.user_id=? AND r.builtin='admin'").all(userId)
        for (const tenant of adminTenants) {
          const remaining = this.db.prepare("SELECT 1 FROM member_roles mr JOIN roles r ON r.tenant_id=mr.tenant_id AND r.id=mr.role_id JOIN memberships m ON m.tenant_id=mr.tenant_id AND m.user_id=mr.user_id JOIN users u ON u.id=mr.user_id WHERE mr.tenant_id=? AND mr.user_id<>? AND r.builtin='admin' AND m.disabled=0 AND u.disabled=0").get(tenant.tenant_id, userId)
          if (!remaining) throw new StoreAccessError('LAST_TENANT_ADMIN', '此账号是租户最后一位有效管理员，不能停用。')
        }
      }
      if (changes.disabled !== undefined) this.db.prepare('UPDATE users SET disabled = ? WHERE id = ?').run(Number(changes.disabled), userId)
      if (changes.passwordHash !== undefined) this.db.prepare('UPDATE users SET password_hash = ? WHERE id = ?').run(changes.passwordHash, userId)
      return this.finishUpdate(userId, changes.disabled === true || changes.passwordHash !== undefined)
    })
  }
  async changePassword(userId, oldHash, newHash) {
    return this.transaction(() => {
      const result = this.db.prepare('UPDATE users SET password_hash = ? WHERE id = ? AND password_hash = ? AND disabled = 0').run(newHash, userId, oldHash)
      return result.changes ? this.finishUpdate(userId, true) : undefined
    })
  }
  async getUser(userId) { return this.userFrom(this.db.prepare('SELECT * FROM users WHERE id=?').get(userId)) }
  async findUser(username, tenantId) {
    // An unscoped login can only resolve the platform administrator. Never pick
    // an arbitrary same-named tenant account, including when checking passwords.
    const row = tenantId === undefined
      ? this.db.prepare("SELECT * FROM users WHERE username=? AND role='superadmin'").get(username)
      : this.db.prepare('SELECT u.* FROM users u JOIN memberships m ON m.user_id=u.id WHERE m.tenant_id=? AND m.login_name=?').get(tenantId, username)
    return this.userFrom(row)
  }
  async listLoginTenants() { return this.db.prepare('SELECT id AS tenantId,name FROM tenants WHERE disabled=0 ORDER BY name,id').all() }
  principalFrom(row) {
    if (!row) return undefined
    const roleIds = this.db.prepare('SELECT role_id FROM member_roles WHERE user_id=? AND tenant_id=?').all(row.id, row.tenant_id).map(item => item.role_id)
    return { userId: row.id, username: row.username, tenantId: row.tenant_id, role: row.role, roleIds, tenantAdmin: roleIds.includes(`${row.tenant_id}:admin`) }
  }
  async getPrincipal(userId, tenantId) {
    const query = 'SELECT u.id,u.username,u.role,m.tenant_id FROM users u JOIN memberships m ON m.user_id=u.id JOIN tenants t ON t.id=m.tenant_id WHERE u.id=? AND u.disabled=0 AND m.disabled=0 AND t.disabled=0'
    const row = tenantId === undefined ? this.db.prepare(query + ' ORDER BY m.legacy_runtime DESC,t.created_at,m.tenant_id LIMIT 1').get(userId) : this.db.prepare(query + ' AND m.tenant_id=?').get(userId, tenantId)
    return this.principalFrom(row)
  }
  async putSession(item) {
    this.db.prepare('INSERT INTO sessions VALUES (?, ?, ?, ?, ?)').run(item.tokenHash, item.userId, item.tenantId, item.expiresAt, item.createdAt)
  }
  async getSession(hash, now) {
    const row = this.db.prepare('SELECT s.*,u.id,u.username,u.role FROM sessions s JOIN users u ON u.id=s.user_id JOIN memberships m ON m.user_id=s.user_id AND m.tenant_id=s.tenant_id JOIN tenants t ON t.id=m.tenant_id WHERE s.token_hash=? AND s.expires_at>? AND u.disabled=0 AND m.disabled=0 AND t.disabled=0').get(hash, now)
    if (!row) return undefined
    const integration = this.integrations.session(hash)
    if (integration === null || integration && row.role !== 'user') return undefined
    return { tokenHash: row.token_hash, userId: row.user_id, tenantId: row.tenant_id, expiresAt: row.expires_at, createdAt: row.created_at, principal: { ...this.principalFrom(row), ...(integration ? { integration, tenantAdmin: false } : {}) } }
  }
  async deleteSession(hash) { this.db.prepare('DELETE FROM sessions WHERE token_hash = ?').run(hash) }
  async deleteExpiredSessions(now) { this.db.prepare('DELETE FROM sessions WHERE expires_at <= ?').run(now) }
  async consumeLoginAttempt(key, now, windowMs, limit) {
    this.db.prepare('DELETE FROM login_attempts WHERE window_start <= ?').run(now - windowMs)
    const row = this.db.prepare('INSERT INTO login_attempts VALUES (?, ?, 1) ON CONFLICT(key) DO UPDATE SET attempts = attempts + 1 RETURNING attempts').get(key, now)
    return row.attempts <= limit
  }
  async clearLoginAttempts(key) { this.db.prepare('DELETE FROM login_attempts WHERE key = ?').run(key) }
  async close() { this.db.close() }
}
