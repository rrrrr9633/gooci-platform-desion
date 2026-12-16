import { randomUUID, createHash } from 'node:crypto'
import { StoreAccessError, StoreConflict } from '@gooci/dsh-storage'
import { analyticsManifest, dependencies, CAPABILITIES } from '@gooci/dsh-analytics-core'

const fail = (code, message, status) => { throw new StoreAccessError(code, message, status) }
const parse = value => JSON.parse(value)
const stamp = () => Date.now()

/** Frozen compatibility inventory; newly discovered tools are never included implicitly. */
export const nativeTools = ['ask_user_question', 'bash', 'pwsh', 'create_goal', 'edit', 'exit_plan_mode', 'get_goal', 'glob', 'grep',
  'interrupt_agent', 'job_kill', 'job_list', 'job_output', 'list_agents', 'present', 'read', 'read_image',
  'schedule_create', 'schedule_delete', 'schedule_list', 'schedule_update', 'send_message', 'skill', 'subagent',
  'subagent_fork', 'todo_write', 'update_goal', 'web_fetch', 'web_search', 'workflow', 'working_directory', 'write', 'run_code', 'write_stdin']

/** Upgrade only identity-domain tables; native DSH logs and files are untouched. */
export function migrateRbac(db) {
  db.exec(`
    ALTER TABLE tenants ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE tenants ADD COLUMN revision INTEGER NOT NULL DEFAULT 1;
    ALTER TABLE tenants ADD COLUMN legacy_owner TEXT;
    ALTER TABLE memberships ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0;
    ALTER TABLE memberships ADD COLUMN preferred_solution TEXT;
    ALTER TABLE memberships ADD COLUMN legacy_runtime INTEGER NOT NULL DEFAULT 0;
    UPDATE memberships SET legacy_runtime=1 WHERE tenant_id=(SELECT MIN(previous.tenant_id) FROM memberships previous WHERE previous.user_id=memberships.user_id);
    CREATE TABLE roles (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), name TEXT NOT NULL, builtin TEXT, UNIQUE(tenant_id,name), UNIQUE(tenant_id,id));
    CREATE TABLE member_roles (tenant_id TEXT NOT NULL, user_id TEXT NOT NULL, role_id TEXT NOT NULL, PRIMARY KEY(tenant_id,user_id,role_id), FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id), FOREIGN KEY(tenant_id,role_id) REFERENCES roles(tenant_id,id));
    CREATE TABLE resources (id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('preset','mcp','tool')), name TEXT NOT NULL, config TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1);
    CREATE TABLE tenant_grants (tenant_id TEXT NOT NULL REFERENCES tenants(id), resource_id TEXT NOT NULL REFERENCES resources(id), PRIMARY KEY(tenant_id,resource_id));
    CREATE TABLE solution_versions (id TEXT PRIMARY KEY, solution_id TEXT NOT NULL, owner_tenant TEXT REFERENCES tenants(id), name TEXT NOT NULL, version INTEGER NOT NULL, manifest TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, UNIQUE(solution_id,version));
    CREATE TABLE tenant_solutions (tenant_id TEXT NOT NULL REFERENCES tenants(id), version_id TEXT NOT NULL REFERENCES solution_versions(id), PRIMARY KEY(tenant_id,version_id));
    CREATE TABLE role_permissions (tenant_id TEXT NOT NULL, role_id TEXT NOT NULL, version_id TEXT NOT NULL REFERENCES solution_versions(id), action TEXT NOT NULL CHECK(action = 'solution:use'), PRIMARY KEY(tenant_id,role_id,version_id), FOREIGN KEY(tenant_id,role_id) REFERENCES roles(tenant_id,id));
    CREATE TABLE tenant_resource_bindings (tenant_id TEXT NOT NULL REFERENCES tenants(id), resource_id TEXT NOT NULL REFERENCES resources(id), config TEXT NOT NULL, secret TEXT, PRIMARY KEY(tenant_id,resource_id));
    CREATE TABLE native_session_bindings (tenant_id TEXT NOT NULL, user_id TEXT NOT NULL, session_id TEXT NOT NULL, version_id TEXT NOT NULL REFERENCES solution_versions(id), created_at INTEGER NOT NULL, PRIMARY KEY(tenant_id,user_id,session_id), FOREIGN KEY(user_id,tenant_id) REFERENCES memberships(user_id,tenant_id));
    CREATE TABLE audit_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, tenant_id TEXT REFERENCES tenants(id), actor_id TEXT, action TEXT NOT NULL, target TEXT, details TEXT NOT NULL, created_at INTEGER NOT NULL);
    CREATE INDEX audit_tenant_time ON audit_logs(tenant_id,id);
    CREATE INDEX member_roles_user ON member_roles(user_id,tenant_id);
    PRAGMA user_version = 4;
  `)
  for (const name of ['standard', 'minimal']) db.prepare('INSERT INTO resources(id,kind,name,config) VALUES (?,?,?,?)').run(`preset:${name}`, 'preset', name === 'standard' ? '通用助手' : '精简助手', JSON.stringify({ presetId: name }))
  for (const name of nativeTools) db.prepare('INSERT INTO resources(id,kind,name,config) VALUES (?,?,?,?)').run(`tool:${name}`, 'tool', name, JSON.stringify({ toolName: name }))
  for (const preset of ['standard', 'minimal']) {
    const tools = preset === 'minimal' ? ['bash', 'pwsh', 'write_stdin'] : nativeTools
    const manifest = { preset: `preset:${preset}`, tools: tools.map(name => `tool:${name}`), mcps: [], instructions: '', snapshots: {} }
    db.prepare('INSERT INTO solution_versions VALUES (?,?,?,?,?,?,0,?)').run(`native-${preset}-v1`, `native-${preset}`, null, preset === 'standard' ? '通用助手' : '精简助手', 1, JSON.stringify(manifest), stamp())
  }
  for (const tenant of db.prepare('SELECT id FROM tenants').all()) {
    const members = db.prepare('SELECT user_id FROM memberships WHERE tenant_id = ? ORDER BY user_id').all(tenant.id)
    if (members.length === 1) db.prepare('UPDATE tenants SET legacy_owner = ? WHERE id = ?').run(members[0].user_id, tenant.id)
    initializeTenant(db, tenant.id)
    // Preserve the two shipped capabilities of existing accounts, without a wildcard grant.
    grantNative(db, tenant.id)
    for (const member of members) db.prepare('INSERT INTO member_roles VALUES (?,?,?)').run(tenant.id, member.user_id, `${tenant.id}:member`)
  }
}

export function initializeTenant(db, tenantId) {
  for (const [suffix, name] of [['admin', '租户管理员'], ['member', '普通成员']]) db.prepare('INSERT OR IGNORE INTO roles VALUES (?,?,?,?)').run(`${tenantId}:${suffix}`, tenantId, name, suffix)
}

/** Only the existing platform user-creation flow provisions compatibility capabilities. */
export function grantNative(db, tenantId) {
  for (const resource of ['preset:standard', 'preset:minimal', ...nativeTools.map(name => `tool:${name}`)]) db.prepare('INSERT OR IGNORE INTO tenant_grants VALUES (?,?)').run(tenantId, resource)
  for (const version of ['native-standard-v1', 'native-minimal-v1']) {
    db.prepare('INSERT OR IGNORE INTO tenant_solutions VALUES (?,?)').run(tenantId, version)
    db.prepare("INSERT OR IGNORE INTO role_permissions VALUES (?,?,?,'solution:use')").run(tenantId, `${tenantId}:member`, version)
  }
}

/** Provider-owned tenant transactions and bounded resource delegation. */
export class RbacStore {
  actor(principal, tenantId) {
    if (principal.integration && tenantId !== principal.tenantId) fail('TENANT_SCOPE', '嵌入会话不能切换租户。')
    const user = this.db.prepare('SELECT role,disabled FROM users WHERE id = ?').get(principal.userId)
    if (!user || user.disabled) fail('FORBIDDEN', '账号不可用。')
    if (user.role === 'superadmin') return true
    if (principal.tenantId !== tenantId) fail('TENANT_SCOPE', '不能管理其他租户。')
    const member = this.db.prepare('SELECT m.disabled,t.disabled AS tenant_disabled FROM memberships m JOIN tenants t ON t.id=m.tenant_id WHERE m.user_id=? AND m.tenant_id=?').get(principal.userId, tenantId)
    if (!member || member.disabled || member.tenant_disabled) fail('TENANT_DISABLED', '租户成员不可用。')
    return false
  }
  administrator(principal, tenantId) {
    if (principal.integration) fail('ADMIN_REQUIRED', '嵌入会话不能执行管理操作。')
    if (this.actor(principal, tenantId)) return
    if (!this.db.prepare("SELECT 1 FROM member_roles mr JOIN roles r ON r.id=mr.role_id AND r.tenant_id=mr.tenant_id WHERE mr.tenant_id=? AND mr.user_id=? AND r.builtin='admin'").get(tenantId, principal.userId)) fail('TENANT_ADMIN_REQUIRED', '仅租户管理员可以管理租户。')
  }
  platform(principal) { if (!this.actor(principal, principal.tenantId)) fail('PLATFORM_ADMIN_REQUIRED', '仅平台管理员可以执行此操作。') }
  tenant(tenantId) { if (!this.db.prepare('SELECT id FROM tenants WHERE id=?').get(tenantId)) fail('NOT_FOUND', '租户不存在。', 404) }
  roleIn(tenantId, roleId) {
    const role = this.db.prepare('SELECT * FROM roles WHERE tenant_id=? AND id=?').get(tenantId, roleId)
    if (!role) fail('NOT_FOUND', '角色不存在。', 404)
    return role
  }
  bump(tenantId) { this.db.prepare('UPDATE tenants SET revision=revision+1 WHERE id=?').run(tenantId) }
  async appendAudit({ tenantId = null, actorId = null, action, target = null, details = {} }) {
    this.db.prepare('INSERT INTO audit_logs(tenant_id,actor_id,action,target,details,created_at) VALUES (?,?,?,?,?,?)').run(tenantId, actorId, action, target, JSON.stringify(details), stamp())
  }
  async listTenants(userId) {
    return this.db.prepare(`SELECT t.id,t.name,t.disabled,m.disabled AS membership_disabled FROM tenants t JOIN memberships m ON m.tenant_id=t.id JOIN users u ON u.id=m.user_id WHERE u.id=? AND u.disabled=0 ORDER BY t.created_at,t.id`).all(userId)
      .map(row => ({ tenantId: row.id, name: row.name, disabled: Boolean(row.disabled || row.membership_disabled) }))
  }
  mcpOwner(id) { if (!id) return null; return this.db.prepare('SELECT tenant_id FROM mcp_connections WHERE resource_id=?').get(id)?.tenant_id ?? null }
  resourceScope(id, tenantId) {
    const row = this.db.prepare('SELECT kind,config FROM resources WHERE id=?').get(id)
    const owner = this.mcpOwner(row?.kind === 'tool' ? parse(row.config).mcpId : id)
    if (owner && owner !== tenantId) fail('RESOURCE_SCOPE', '租户自建 MCP 及其工具只能用于所属租户。')
  }
  mcpAccessSync(principal, { tenantId = principal.tenantId, scope = 'tenant', id } = {}) {
    if (scope === 'platform') this.platform(principal)
    else { this.administrator(principal, tenantId); this.tenant(tenantId) }
    const owner = scope === 'platform' ? null : tenantId
    if (id) {
      const row = this.db.prepare("SELECT * FROM resources WHERE id=? AND kind='mcp'").get(id)
      if (!row || this.mcpOwner(id) !== owner) fail('RESOURCE_SCOPE', '只能管理此范围内创建的 MCP。')
      return { ...row, config: parse(row.config), headers: this.db.prepare('SELECT headers FROM mcp_connections WHERE resource_id=?').get(id)?.headers }
    }
  }
  async mcpAccess(principal, options) { return this.mcpAccessSync(principal, options) }
  resourceRows() { return this.db.prepare('SELECT * FROM resources ORDER BY kind,name,id').all().map(row => ({ id: row.id, kind: row.kind, name: row.name, description: row.description, config: parse(row.config), disabled: Boolean(row.disabled), revision: row.revision, ...(row.kind === 'mcp' ? { tenantId: this.mcpOwner(row.id), hasHeaders: Boolean(this.db.prepare('SELECT headers FROM mcp_connections WHERE resource_id=?').get(row.id)?.headers) } : {}) })) }
  solutionRows() { return this.db.prepare('SELECT * FROM solution_versions ORDER BY name,version DESC').all().map(row => ({ id: row.id, solutionId: row.solution_id, tenantId: row.owner_tenant, name: row.name, version: row.version, manifest: parse(row.manifest), disabled: Boolean(row.disabled), createdAt: row.created_at })) }
  async rbacRead(principal, kind, options = {}) {
    const tenantId = options.tenantId ?? principal.tenantId
    if (kind === 'platform') {
      this.platform(principal)
      return { tenants: this.db.prepare('SELECT id AS tenantId,name,disabled,revision FROM tenants ORDER BY created_at,id').all(), resources: this.resourceRows(), solutions: this.solutionRows() }
    }
    if (kind === 'solutions') return (await this.accessSnapshot(principal)).solutions
    this.administrator(principal, tenantId); this.tenant(tenantId)
    if (kind === 'audit') return this.db.prepare('SELECT id,actor_id AS actorId,action,target,details,created_at AS createdAt FROM audit_logs WHERE tenant_id=? ORDER BY id DESC LIMIT 100').all(tenantId).map(row => ({ ...row, details: parse(row.details) }))
    if (kind !== 'tenant') fail('INVALID_REQUEST', '请求无效。', 400)
    const resources = this.resourceRows().filter(row => this.db.prepare('SELECT 1 FROM tenant_grants WHERE tenant_id=? AND resource_id=?').get(tenantId, row.id))
    const solutions = this.solutionRows().filter(row => this.db.prepare('SELECT 1 FROM tenant_solutions WHERE tenant_id=? AND version_id=?').get(tenantId, row.id))
    const roles = this.db.prepare('SELECT id,name,builtin FROM roles WHERE tenant_id=? ORDER BY name').all(tenantId).map(row => ({ ...row, analytics: this.db.prepare('SELECT solution_version_id AS solutionVersionId, action FROM role_solution_capabilities WHERE tenant_id=? AND role_id=?').all(tenantId, row.id), solutions: this.db.prepare('SELECT version_id FROM role_permissions WHERE tenant_id=? AND role_id=? ORDER BY version_id').all(tenantId, row.id).map(item => item.version_id) }))
    const members = this.db.prepare('SELECT u.id AS userId,u.username,u.role AS account_role,u.disabled AS account_disabled,m.disabled FROM memberships m JOIN users u ON u.id=m.user_id WHERE m.tenant_id=? ORDER BY u.username').all(tenantId)
      .map(row => ({ userId: row.userId, username: row.username, disabled: Boolean(row.disabled), accountDisabled: Boolean(row.account_disabled), accountProtected: row.account_role === 'superadmin', roles: this.db.prepare('SELECT role_id FROM member_roles WHERE tenant_id=? AND user_id=?').all(tenantId, row.userId).map(item => item.role_id) }))
    const bindings = this.db.prepare('SELECT resource_id AS resourceId,config,secret IS NOT NULL AS hasCredential FROM tenant_resource_bindings WHERE tenant_id=?').all(tenantId).map(row => ({ ...row, config: { hasHeaders: Boolean(parse(row.config).headers) }, hasCredential: Boolean(row.hasCredential) }))
    return { tenant: this.db.prepare('SELECT id AS tenantId,name,disabled,revision FROM tenants WHERE id=?').get(tenantId), members, roles, resources, solutions, bindings }
  }
  validateManifest(tenantId, input) {
    const preset = this.db.prepare("SELECT * FROM resources WHERE id=? AND kind='preset' AND disabled=0").get(input.preset)
    if (!preset) fail('RESOURCE_UNAVAILABLE', '预设不可用。', 400)
    const manifest = { preset: input.preset, tools: input.tools ?? [], mcps: input.mcps ?? [], instructions: input.instructions ?? '', snapshots: {} }
    const analytics = analyticsManifest(input.analytics)
    if (analytics) {
      if (!tenantId) fail('SOURCE_BINDING_REQUIRED', '分析方案需绑定到目标租户的数据源。', 400)
      manifest.analytics = analytics
      for (const source of analytics.dataSources) {
        const row = this.sourceBinding(tenantId, source)
        if (!row || row.disabled) fail('SOURCE_UNAVAILABLE', '数据源版本不可用。', 400)
        const config = parse(row.data).config
        if (!manifest.mcps.includes(config.mcpResourceId) || Object.values(config.operations).some(op => !manifest.tools.includes(op.toolResourceId))) fail('MCP_DEPENDENCY', '方案必须显式包含数据源依赖的 MCP 和工具。', 400)
      }
    }
    for (const [id, kind] of [[manifest.preset, 'preset'], ...manifest.tools.map(id => [id, 'tool']), ...manifest.mcps.map(id => [id, 'mcp'])]) {
      const row = this.db.prepare('SELECT * FROM resources WHERE id=? AND kind=? AND disabled=0').get(id, kind)
      if (!row) fail('RESOURCE_UNAVAILABLE', '资源不可用。', 400)
      this.resourceScope(id, tenantId)
      if (tenantId && !this.db.prepare('SELECT 1 FROM tenant_grants WHERE tenant_id=? AND resource_id=?').get(tenantId, id)) fail('GRANT_CEILING', '方案包含未授予租户的资源。')
      manifest.snapshots[id] = { revision: row.revision, config: parse(row.config) }
    }
    if (input.presetConfig) manifest.snapshots[manifest.preset].config = input.presetConfig
    for (const id of manifest.tools) {
      const config = manifest.snapshots[id].config
      if (config.mcpId && !manifest.mcps.includes(config.mcpId)) fail('MCP_DEPENDENCY', 'MCP 工具必须同时包含所属的 MCP。', 400)
    }
    return manifest
  }
  sourceBinding(tenantId, source) {
    return this.db.prepare('SELECT v.data,s.disabled FROM analytics_source_versions v JOIN analytics_sources s ON s.tenant_id=v.tenant_id AND s.id=v.source_id WHERE v.tenant_id=? AND v.id=? AND s.id=?').get(tenantId, source.sourceVersionId, source.sourceId)
  }
  unavailableSources(tenantId, manifest) {
    return (manifest.analytics?.dataSources ?? []).filter(source => { const row = this.sourceBinding(tenantId, source); return !row || row.disabled })
  }
  assertDependencies(tenantId, versionId) {
    const row = this.db.prepare('SELECT * FROM solution_versions WHERE id=? AND disabled=0').get(versionId)
    if (!row || (row.owner_tenant && row.owner_tenant !== tenantId)) fail('SOLUTION_UNAVAILABLE', '方案不可用。')
    const manifest = parse(row.manifest)
    if (this.unavailableSources(tenantId, manifest).length) fail('SOURCE_UNAVAILABLE', '分析方案的数据源不可用，请在 AI 大屏的数据源中心处理。')
    const missing = dependencies(manifest).filter(id => !this.db.prepare('SELECT 1 FROM tenant_grants g JOIN resources r ON r.id=g.resource_id WHERE g.tenant_id=? AND g.resource_id=? AND r.disabled=0').get(tenantId, id))
    if (missing.length) fail('GRANT_CEILING', `方案「${row.name}」缺少资源授权：${missing.map(id => this.db.prepare('SELECT name FROM resources WHERE id=?').get(id)?.name ?? id).join('、')}。请勾选「同时授予所需资源」，或先授予这些资源。`)
    return row
  }
  deliverSolution(tenantId, versionId, options) {
    let row = this.db.prepare('SELECT * FROM solution_versions WHERE id=? AND disabled=0').get(versionId)
    if (!row) fail('SOLUTION_UNAVAILABLE', '方案不可用。')
    const foreign = row.owner_tenant && row.owner_tenant !== tenantId
    if (foreign && !options.copyTenantSolutions) fail('SOLUTION_OWNER', '其他租户的方案需以副本交付，原方案不会改变。')
    const manifest = parse(row.manifest), added = []
    if (foreign && manifest.analytics) fail('SOURCE_SCOPE', '分析方案绑定本租户的数据源，请在目标租户的 AI 大屏中创建方案。')
    for (const id of dependencies(manifest)) {
      const resource = this.db.prepare('SELECT name,disabled FROM resources WHERE id=?').get(id)
      this.resourceScope(id, tenantId)
      if (!resource || resource.disabled) fail('RESOURCE_UNAVAILABLE', `方案「${row.name}」的资源「${resource?.name ?? id}」不可用，请先在资源管理中处理。`)
      if (options.includeDependencies && this.db.prepare('INSERT OR IGNORE INTO tenant_grants VALUES (?,?)').run(tenantId, id).changes) added.push(id)
    }
    let copy
    if (foreign) {
      const solutionId = `delivery:${tenantId}:${row.id}`
      const existing = this.db.prepare('SELECT * FROM solution_versions WHERE solution_id=? AND version=1').get(solutionId)
      if (existing?.disabled) fail('SOLUTION_UNAVAILABLE', '该方案的交付副本已停用，请先在租户方案中启用。')
      if (existing) row = existing
      else {
        const id = randomUUID()
        this.db.prepare('INSERT INTO solution_versions VALUES (?,?,?,?,?,?,0,?)').run(id, solutionId, tenantId, row.name, 1, row.manifest, stamp())
        copy = { sourceId: row.id, id }; row = this.db.prepare('SELECT * FROM solution_versions WHERE id=?').get(id)
      }
    }
    this.assertDependencies(tenantId, row.id)
    return { id: row.id, added, copy }
  }
  async rbacWrite(principal, command, input) {
    return this.transaction(() => {
      let tenantId = input.tenantId ?? principal.tenantId, result = {}, target = tenantId
      if (['tenant.create', 'tenant.status', 'resource.put', 'resource.describe', 'resource.status', 'tenant.grants', 'tenant.solutions'].includes(command)) this.platform(principal)
      else this.administrator(principal, tenantId)
      if (command === 'tenant.create') {
        tenantId = randomUUID(); target = tenantId
        this.db.prepare('INSERT INTO tenants(id,name,created_at) VALUES (?,?,?)').run(tenantId, input.name, stamp()); initializeTenant(this.db, tenantId)
        result = { tenantId }
      } else if (command === 'resource.put') {
        target = input.id
        const previous = this.db.prepare('SELECT * FROM resources WHERE id=?').get(input.id)
        if (previous && (previous.kind !== input.kind || previous.config !== JSON.stringify(input.config))) fail('IMMUTABLE_RESOURCE', '请用新的资源 ID 发布资源配置，已有方案引用不可修改。', 409)
        this.db.prepare(`INSERT INTO resources(id,kind,name,config,description,description_manual) VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,
          description=CASE WHEN excluded.description_manual=1 THEN excluded.description ELSE resources.description END,
          description_manual=CASE WHEN excluded.description_manual=1 THEN 1 ELSE resources.description_manual END`).run(input.id, input.kind, input.name, JSON.stringify(input.config), input.description ?? '', Number(input.description !== undefined))
        result = { id: input.id }
      } else if (command === 'resource.describe') {
        if (!this.db.prepare('UPDATE resources SET description=?,description_manual=1 WHERE id=?').run(input.description, input.id).changes) fail('NOT_FOUND', '资源不存在。', 404)
        result = { id: input.id }; target = input.id
      } else if (command === 'resource.status') {
        if (!this.db.prepare('UPDATE resources SET disabled=?,revision=revision+1 WHERE id=?').run(Number(input.disabled), input.id).changes) fail('NOT_FOUND', '资源不存在。', 404)
        this.db.prepare('UPDATE tenants SET revision=revision+1').run(); target = input.id
      } else if (command === 'tenant.status') {
        if (input.disabled && this.db.prepare("SELECT 1 FROM memberships m JOIN users u ON u.id=m.user_id WHERE m.tenant_id=? AND u.role='superadmin'").get(tenantId)) fail('PROTECTED', '平台管理员所属的系统租户不能停用。')
        this.tenant(tenantId); this.db.prepare('UPDATE tenants SET disabled=? WHERE id=?').run(Number(input.disabled), tenantId)
        if (input.disabled) this.db.prepare('DELETE FROM sessions WHERE tenant_id=?').run(tenantId)
      } else if (command === 'tenant.grants') {
        this.tenant(tenantId)
        for (const id of input.resources) { this.resourceScope(id, tenantId); if (!this.db.prepare('SELECT 1 FROM resources WHERE id=? AND disabled=0').get(id)) fail('RESOURCE_UNAVAILABLE', '资源不可用。', 400) }
        this.db.prepare('DELETE FROM tenant_grants WHERE tenant_id=?').run(tenantId)
        for (const id of input.resources) this.db.prepare('INSERT INTO tenant_grants VALUES (?,?)').run(tenantId, id)
      } else if (command === 'tenant.solutions') {
        this.tenant(tenantId)
        const delivered = input.solutions.map(id => this.deliverSolution(tenantId, id, input))
        this.db.prepare('DELETE FROM tenant_solutions WHERE tenant_id=?').run(tenantId)
        for (const id of new Set(delivered.map(item => item.id))) this.db.prepare('INSERT INTO tenant_solutions VALUES (?,?)').run(tenantId, id)
        result = { grantedResources: [...new Set(delivered.flatMap(item => item.added))], copiedSolutions: delivered.flatMap(item => item.copy ? [item.copy] : []) }
      } else if (command === 'member.create' || command === 'member.add') {
        this.tenant(tenantId)
        let userId
        if (command === 'member.create') {
          userId = randomUUID()
          this.db.prepare("INSERT INTO users(id,username,password_hash,disabled,created_at,role) VALUES (?,?,?,0,?,'user')").run(userId, input.username, input.passwordHash, stamp())
        } else {
          this.platform(principal)
          const user = this.db.prepare("SELECT u.id FROM users u JOIN memberships m ON m.user_id=u.id WHERE m.tenant_id=? AND m.login_name=? AND u.disabled=0 AND u.role='user'").get(input.sourceTenantId, input.username)
          if (!user) fail('NOT_FOUND', '可添加的账号不存在。', 404)
          userId = user.id
        }
        this.db.prepare("INSERT INTO memberships(user_id,tenant_id,role,login_name) VALUES (?,?,'member',?)").run(userId, tenantId, input.username)
        const roleIds = input.roles ?? [`${tenantId}:member`]
        for (const roleId of roleIds) { this.roleIn(tenantId, roleId); this.db.prepare('INSERT INTO member_roles VALUES (?,?,?)').run(tenantId, userId, roleId) }
        result = { userId, tenantId }; target = userId
      } else if (command === 'member.update') {
        const member = this.db.prepare('SELECT * FROM memberships WHERE user_id=? AND tenant_id=?').get(input.userId, tenantId)
        if (!member) fail('NOT_FOUND', '成员不存在。', 404)
        const user = this.db.prepare('SELECT role FROM users WHERE id=?').get(input.userId)
        if (user.role === 'superadmin') fail('PROTECTED', '平台管理员账号受保护。')
        const isAdmin = this.db.prepare("SELECT 1 FROM member_roles mr JOIN roles r ON r.id=mr.role_id AND r.tenant_id=mr.tenant_id WHERE mr.tenant_id=? AND mr.user_id=? AND r.builtin='admin'").get(tenantId, input.userId)
        const retainsAdmin = input.roles === undefined || input.roles.includes(`${tenantId}:admin`)
        if (isAdmin && (input.disabled === true || !retainsAdmin)) {
          const others = this.db.prepare("SELECT 1 FROM member_roles mr JOIN roles r ON r.id=mr.role_id AND r.tenant_id=mr.tenant_id JOIN memberships m ON m.user_id=mr.user_id AND m.tenant_id=mr.tenant_id JOIN users u ON u.id=mr.user_id WHERE mr.tenant_id=? AND mr.user_id<>? AND r.builtin='admin' AND m.disabled=0 AND u.disabled=0").get(tenantId, input.userId)
          if (!others) fail('LAST_TENANT_ADMIN', '不能移除租户最后一位有效管理员。')
        }
        if (input.roles) {
          for (const roleId of input.roles) this.roleIn(tenantId, roleId)
          this.db.prepare('DELETE FROM member_roles WHERE tenant_id=? AND user_id=?').run(tenantId, input.userId)
          for (const roleId of input.roles) this.db.prepare('INSERT INTO member_roles VALUES (?,?,?)').run(tenantId, input.userId, roleId)
        }
        if (input.disabled !== undefined) this.db.prepare('UPDATE memberships SET disabled=? WHERE user_id=? AND tenant_id=?').run(Number(input.disabled), input.userId, tenantId)
        if (input.disabled) this.db.prepare('DELETE FROM sessions WHERE user_id=? AND tenant_id=?').run(input.userId, tenantId)
        target = input.userId
      } else if (command === 'role.create') {
        const id = randomUUID(); this.db.prepare('INSERT INTO roles(id,tenant_id,name) VALUES (?,?,?)').run(id, tenantId, input.name); result = { id }; target = id
      } else if (command === 'role.permissions') {
        this.roleIn(tenantId, input.roleId)
        for (const id of input.solutions) {
          if (!this.db.prepare('SELECT 1 FROM tenant_solutions WHERE tenant_id=? AND version_id=?').get(tenantId, id)) fail('GRANT_CEILING', '方案未授予此租户。')
          this.assertDependencies(tenantId, id)
        }
        this.db.prepare('DELETE FROM role_permissions WHERE tenant_id=? AND role_id=?').run(tenantId, input.roleId)
        for (const id of input.solutions) this.db.prepare("INSERT INTO role_permissions VALUES (?,?,?,'solution:use')").run(tenantId, input.roleId, id)
        this.db.prepare('DELETE FROM role_solution_capabilities WHERE tenant_id=? AND role_id=? AND solution_version_id NOT IN (SELECT version_id FROM role_permissions WHERE tenant_id=? AND role_id=?)').run(tenantId, input.roleId, tenantId, input.roleId)
        target = input.roleId
      } else if (command === 'role.analytics') {
        this.roleIn(tenantId, input.roleId)
        if (!this.db.prepare('SELECT 1 FROM tenant_solutions WHERE tenant_id=? AND version_id=?').get(tenantId, input.solutionVersionId)) fail('GRANT_CEILING', '方案未授予此租户。')
        if (!input.grantSolution && !this.db.prepare('SELECT 1 FROM role_permissions WHERE tenant_id=? AND role_id=? AND version_id=?').get(tenantId, input.roleId, input.solutionVersionId)) fail('SOLUTION_FORBIDDEN', '请先授予角色该方案的使用权限。')
        const solution = this.assertDependencies(tenantId, input.solutionVersionId), allowed = parse(solution.manifest).analytics?.capabilities ?? []
        if (!Array.isArray(input.actions) || new Set(input.actions).size !== input.actions.length || input.actions.some(a => !CAPABILITIES.includes(a) || !allowed.includes(a))) fail('CAPABILITY_FORBIDDEN', '角色能力不能超过方案范围。')
        if (input.grantSolution) this.db.prepare("INSERT OR IGNORE INTO role_permissions VALUES (?,?,?,'solution:use')").run(tenantId, input.roleId, input.solutionVersionId)
        this.db.prepare('DELETE FROM role_solution_capabilities WHERE tenant_id=? AND role_id=? AND solution_version_id=?').run(tenantId, input.roleId, input.solutionVersionId)
        for (const action of input.actions) this.db.prepare('INSERT INTO role_solution_capabilities VALUES (?,?,?,?)').run(tenantId, input.roleId, input.solutionVersionId, action)
        target = input.roleId
      } else if (command === 'solution.publish') {
        const isPlatform = this.actor(principal, tenantId)
        const owner = isPlatform && input.scope === 'platform' ? null : tenantId
        const solutionId = input.solutionId ?? randomUUID()
        const previous = this.db.prepare('SELECT * FROM solution_versions WHERE solution_id=? ORDER BY version DESC LIMIT 1').get(solutionId)
        if (previous && previous.owner_tenant !== owner) fail('SOLUTION_OWNER', '不能发布其他范围的方案。')
        const version = (previous?.version ?? 0) + 1, id = randomUUID()
        const priorAnalytics = previous && parse(previous.manifest).analytics
        const manifest = this.validateManifest(owner, { ...input, ...(priorAnalytics && input.analytics === undefined ? { analytics: priorAnalytics } : {}) })
        this.db.prepare('INSERT INTO solution_versions VALUES (?,?,?,?,?,?,0,?)').run(id, solutionId, owner, input.name, version, JSON.stringify(manifest), stamp())
        if (owner) this.db.prepare('INSERT INTO tenant_solutions VALUES (?,?)').run(owner, id)
        result = { id, solutionId, version }; target = id
      } else if (command === 'solution.status') {
        const row = this.db.prepare('SELECT owner_tenant FROM solution_versions WHERE id=?').get(input.id)
        if (!row) fail('NOT_FOUND', '方案不存在。', 404)
        if (row.owner_tenant === null) this.platform(principal)
        else if (row.owner_tenant !== tenantId) fail('SOLUTION_OWNER', '不能修改其他租户的方案。')
        this.db.prepare('UPDATE solution_versions SET disabled=? WHERE id=?').run(Number(input.disabled), input.id)
        this.db.prepare('UPDATE tenants SET revision=revision+1').run(); target = input.id
      } else if (command === 'mcp.save' || command === 'mcp.status') {
        const scope = input.scope ?? 'tenant', owner = scope === 'platform' ? null : tenantId
        this.mcpAccessSync(principal, { tenantId, scope, id: input.id })
        if (command === 'mcp.status') {
          this.db.prepare('UPDATE resources SET disabled=?,revision=revision+1 WHERE id=?').run(Number(input.disabled), input.id)
          result = { id: input.id }; target = input.id
        } else {
          const id = input.id ?? 'mcp:' + randomUUID()
          const previous = this.db.prepare('SELECT config FROM resources WHERE id=?').get(id)
          if (previous && parse(previous.config).serverName !== input.serverName) fail('MCP_IDENTITY', '已有 MCP 的命名空间不能修改。')
          const collision = this.resourceRows().some(row => row.kind === 'mcp' && row.id !== id && row.config.serverName === input.serverName && (!this.mcpOwner(row.id) || !owner || this.mcpOwner(row.id) === owner))
          if (collision) fail('MCP_IDENTITY', '此范围已有同名 MCP，请使用不同的命名空间。', 409)
          const config = { serverName: input.serverName, url: input.url, transport: input.transport, credentialRequired: false, userIdentity: input.userIdentity ?? (previous ? parse(previous.config).userIdentity ?? false : false) }
          this.db.prepare(`INSERT INTO resources(id,kind,name,config,description,description_manual) VALUES (?,'mcp',?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,config=excluded.config,revision=revision+1,
            description=CASE WHEN excluded.description_manual=1 THEN excluded.description ELSE resources.description END,
            description_manual=CASE WHEN excluded.description_manual=1 THEN 1 ELSE resources.description_manual END`).run(id, input.name, JSON.stringify(config), input.description ?? '', Number(input.description !== undefined))
          this.db.prepare('INSERT INTO mcp_connections VALUES (?,?,?) ON CONFLICT(resource_id) DO UPDATE SET headers=CASE WHEN ? THEN excluded.headers ELSE headers END').run(id, owner, input.headersSecret ?? null, Number(input.headersSecret !== undefined))
          const toolIds = []
          for (const tool of input.discoveredTools) {
            const toolId = 'tool:mcp:' + createHash('sha256').update(id + '\0' + tool.name).digest('hex').slice(0, 32)
            const toolConfig = { mcpId: id, rawName: tool.name, toolName: tool.toolName }
            this.db.prepare(`INSERT INTO resources(id,kind,name,config,description) VALUES (?,'tool',?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,disabled=0,revision=revision+1,
              description=CASE WHEN resources.description_manual=0 THEN excluded.description ELSE resources.description END`).run(toolId, tool.name, JSON.stringify(toolConfig), tool.description ?? '')
            toolIds.push(toolId)
          }
          for (const tool of this.resourceRows().filter(row => row.kind === 'tool' && row.config.mcpId === id && !toolIds.includes(row.id))) this.db.prepare('UPDATE resources SET disabled=1,revision=revision+1 WHERE id=?').run(tool.id)
          if (owner) for (const resourceId of [id, ...toolIds]) this.db.prepare('INSERT OR IGNORE INTO tenant_grants VALUES (?,?)').run(owner, resourceId)
          result = { id, toolIds }; target = id
        }
        this.db.prepare('UPDATE tenants SET revision=revision+1').run()
      } else if (command === 'binding.put') {
        const resource = this.db.prepare("SELECT r.* FROM resources r JOIN tenant_grants g ON g.resource_id=r.id WHERE g.tenant_id=? AND r.id=? AND r.kind='mcp' AND r.disabled=0").get(tenantId, input.resourceId)
        if (!resource) fail('GRANT_CEILING', 'MCP 未授予此租户。')
        this.resourceScope(input.resourceId, tenantId)
        const config = parse(this.db.prepare('SELECT config FROM tenant_resource_bindings WHERE tenant_id=? AND resource_id=?').get(tenantId, input.resourceId)?.config ?? '{}')
        if (input.headersSecret !== undefined) config.headers = input.headersSecret
        this.db.prepare('INSERT INTO tenant_resource_bindings VALUES (?,?,?,?) ON CONFLICT(tenant_id,resource_id) DO UPDATE SET config=excluded.config,secret=CASE WHEN ? THEN excluded.secret ELSE secret END').run(tenantId, input.resourceId, JSON.stringify(config), input.credential ?? null, Number(input.credential !== undefined))
        target = input.resourceId
      } else fail('INVALID_REQUEST', '请求无效。', 400)
      this.bump(tenantId)
      // Audit commits in the same transaction as the authorization change, without credentials.
      this.db.prepare('INSERT INTO audit_logs(tenant_id,actor_id,action,target,details,created_at) VALUES (?,?,?,?,?,?)').run(tenantId, principal.userId, command, target, JSON.stringify({ changed: true, ...(command === 'tenant.solutions' ? result : {}) }), stamp())
      return { ...result, tenantId }
    })
  }
  async accessSnapshot(principal) {
    const integration = principal.integration ? this.integrations.active(principal) : undefined
    this.actor(principal, principal.tenantId)
    const platform = this.db.prepare('SELECT role FROM users WHERE id=?').get(principal.userId).role === 'superadmin'
    const tenant = this.db.prepare('SELECT * FROM tenants WHERE id=?').get(principal.tenantId)
    if (!tenant || (!platform && tenant.disabled)) fail('TENANT_DISABLED', '租户不可用。')
    const roles = this.db.prepare('SELECT r.id,r.builtin FROM roles r JOIN member_roles mr ON mr.tenant_id=r.tenant_id AND mr.role_id=r.id WHERE mr.user_id=? AND mr.tenant_id=?').all(principal.userId, principal.tenantId)
    const granted = new Set(this.db.prepare('SELECT resource_id FROM tenant_grants WHERE tenant_id=?').all(principal.tenantId).map(row => row.resource_id))
    const resources = this.resourceRows()
    const active = new Set(resources.filter(row => !row.disabled).map(row => row.id))
    const bindings = this.db.prepare('SELECT resource_id,config,secret FROM tenant_resource_bindings WHERE tenant_id=?').all(principal.tenantId).map(row => ({ resourceId: row.resource_id, config: parse(row.config), credential: row.secret }))
    for (const resource of resources.filter(row => row.kind === 'mcp')) {
      const defaults = this.db.prepare('SELECT headers FROM mcp_connections WHERE resource_id=?').get(resource.id)?.headers
      let binding = bindings.find(row => row.resourceId === resource.id)
      if (!binding) { binding = { resourceId: resource.id, config: {}, credential: null }; bindings.push(binding) }
      binding.headers = binding.config.headers ?? defaults ?? null
    }
    const solutions = this.solutionRows().filter(row => !row.disabled && (!integration || integration.solutions.includes(row.id)) && (platform ? !row.tenantId || row.tenantId === principal.tenantId : this.db.prepare(`SELECT 1 FROM tenant_solutions ts JOIN role_permissions rp ON rp.tenant_id=ts.tenant_id AND rp.version_id=ts.version_id JOIN member_roles mr ON mr.tenant_id=rp.tenant_id AND mr.role_id=rp.role_id WHERE ts.tenant_id=? AND ts.version_id=? AND mr.user_id=?`).get(principal.tenantId, row.id, principal.userId)))
      .map(row => {
        const missing = dependencies(row.manifest).filter(id => !active.has(id) || (!platform && !granted.has(id)))
        missing.push(...this.unavailableSources(principal.tenantId, row.manifest).map(source => 'source:' + source.sourceId))
        for (const id of row.manifest.mcps) if ((resources.find(resource => resource.id === id)?.config ?? row.manifest.snapshots[id].config).credentialRequired && !bindings.find(binding => binding.resourceId === id)?.credential) missing.push(id + ':credential')
        const capabilities = row.manifest.analytics ? (platform ? row.manifest.analytics.capabilities : this.db.prepare('SELECT DISTINCT c.action FROM role_solution_capabilities c JOIN member_roles m ON m.tenant_id=c.tenant_id AND m.role_id=c.role_id WHERE c.tenant_id=? AND c.solution_version_id=? AND m.user_id=?').all(principal.tenantId, row.id, principal.userId).map(r => r.action).filter(a => row.manifest.analytics.capabilities.includes(a))) : undefined
        return { ...row, available: missing.length === 0, missing, ...(capabilities ? { capabilities } : {}) }
      })
    const membership = this.db.prepare('SELECT preferred_solution,legacy_runtime FROM memberships WHERE tenant_id=? AND user_id=?').get(principal.tenantId, principal.userId)
    return { platform, tenantId: principal.tenantId, userId: principal.userId, revision: tenant.revision, legacyOwner: tenant.legacy_owner, legacyRuntime: !integration && Boolean(membership?.legacy_runtime), preferredSolution: membership?.preferred_solution, tenantAdmin: !integration && roles.some(row => row.builtin === 'admin'), roleIds: roles.map(row => row.id), resources, solutions, bindings }
  }
  async setPreferredSolution(principal, versionId) {
    const snapshot = await this.accessSnapshot(principal)
    if (!snapshot.solutions.some(row => row.id === versionId && row.available)) fail('SOLUTION_FORBIDDEN', '没有此方案的使用权限。')
    this.db.prepare('UPDATE memberships SET preferred_solution=? WHERE tenant_id=? AND user_id=?').run(versionId, principal.tenantId, principal.userId)
  }
  async bindNativeSession(principal, sessionId, versionId, replace = false) {
    const snapshot = await this.accessSnapshot(principal)
    if (!snapshot.solutions.some(row => row.id === versionId && row.available)) fail('SOLUTION_FORBIDDEN', '没有此方案的使用权限。')
    const existing = await this.nativeSessionBinding(principal, sessionId)
    if (existing && existing.versionId !== versionId && !replace) fail('SOLUTION_LOCKED', '会话已绑定其他方案版本。', 409)
    if (principal.integration) {
      this.db.prepare(`INSERT INTO integration_native_bindings VALUES (?,?,?,?,?) ON CONFLICT(client_id,tenant_id,user_id,session_id) DO UPDATE SET version_id=excluded.version_id`).run(principal.integration.clientId, principal.tenantId, principal.userId, sessionId, versionId)
      return { versionId }
    }
    this.db.prepare('INSERT OR IGNORE INTO native_session_bindings VALUES (?,?,?,?,?)').run(principal.tenantId, principal.userId, sessionId, versionId, stamp())
    if (replace) this.db.prepare('UPDATE native_session_bindings SET version_id=? WHERE tenant_id=? AND user_id=? AND session_id=?').run(versionId, principal.tenantId, principal.userId, sessionId)
    return { versionId }
  }
  async nativeSessionBinding(principal, sessionId) {
    if (principal.integration) return this.db.prepare('SELECT version_id AS versionId FROM integration_native_bindings WHERE client_id=? AND tenant_id=? AND user_id=? AND session_id=?').get(principal.integration.clientId, principal.tenantId, principal.userId, sessionId)
    return this.db.prepare('SELECT version_id AS versionId FROM native_session_bindings WHERE tenant_id=? AND user_id=? AND session_id=?').get(principal.tenantId, principal.userId, sessionId)
  }
}
