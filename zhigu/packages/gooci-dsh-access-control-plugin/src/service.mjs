import { randomBytes, createCipheriv, createDecipheriv } from 'node:crypto'
import { readFile, writeFile, mkdir, lstat } from 'node:fs/promises'
import { join } from 'node:path'
import { StoreAccessError, StoreConflict } from '@gooci/dsh-storage'
import { HttpError, json, onlyKeys, readJson } from '@gooci/dsh-auth-plugin/http'
import { credentials, hashPassword } from '@gooci/dsh-auth-plugin/password'
import { load } from 'js-yaml'
import { connectMcp, publicToolName } from './mcp.mjs'
import { entryListSchema } from '@deepseek-ai/cordis-plugin-include'

const fields = {
  'tenant.create': ['name'], 'tenant.status': ['tenantId', 'disabled'],
  'resource.put': ['id', 'kind', 'name', 'description', 'config'], 'resource.describe': ['id', 'description'], 'resource.status': ['id', 'disabled'],
  'tenant.grants': ['tenantId', 'resources'], 'tenant.solutions': ['tenantId', 'solutions', 'includeDependencies', 'copyTenantSolutions'],
  'member.create': ['tenantId', 'username', 'password', 'roles'], 'member.add': ['tenantId', 'sourceTenantId', 'username', 'roles'],
  'member.update': ['tenantId', 'userId', 'roles', 'disabled'], 'role.create': ['tenantId', 'name'],
  'role.permissions': ['tenantId', 'roleId', 'solutions'],
  'role.analytics': ['tenantId', 'roleId', 'solutionVersionId', 'actions', 'grantSolution'],
  'solution.publish': ['tenantId', 'scope', 'solutionId', 'name', 'preset', 'tools', 'mcps', 'instructions', 'analytics'],
  'solution.status': ['tenantId', 'id', 'disabled'], 'binding.put': ['tenantId', 'resourceId', 'credential', 'headers'],
  'mcp.save': ['tenantId', 'scope', 'id', 'name', 'description', 'serverName', 'url', 'transport', 'headers', 'userIdentity'],
  'mcp.test': ['tenantId', 'scope', 'id', 'name', 'description', 'serverName', 'url', 'transport', 'headers', 'userIdentity'],
  'mcp.status': ['tenantId', 'scope', 'id', 'disabled'],
}
const bad = message => { throw new HttpError(400, 'INVALID_BODY', message) }
function string(value, label, max = 128) { if (typeof value !== 'string' || !value.trim() || value.length > max || /[\u0000-\u001f]/.test(value)) bad(`${label}无效。`); return value }
function identifiers(value, label) { if (!Array.isArray(value) || value.length > 256 || new Set(value).size !== value.length) bad(`${label}无效。`); value.forEach(id => string(id, label)); return value }
function data(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) bad('配置需要是一个对象。')
  const visit = node => { if (!node || typeof node !== 'object') return; for (const [key, child] of Object.entries(node)) { if (['__jsExpr', '__proto__', 'constructor', 'prototype'].includes(key)) bad('配置不能包含可执行表达式。'); visit(child) } }
  visit(value)
}
function headers(value) {
  data(value)
  if (JSON.stringify(value).length > 16384 || Object.keys(value).length > 32) bad('请求头过长。')
  if (new Set(Object.keys(value).map(key => key.toLowerCase())).size !== Object.keys(value).length) bad('请求头不能重复。')
  for (const [key, val] of Object.entries(value)) if (!/^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/.test(key) || /^(host|cookie|connection|content-length|transfer-encoding|x-gooci-tenant|mcp-.+)$/i.test(key) || typeof val !== 'string' || /[\r\n\u0000]/.test(val)) bad('请求头无效。')
}
function validate(command, body) {
  if (!fields[command]) throw new HttpError(404, 'NOT_FOUND', '操作不存在。')
  onlyKeys(body, fields[command])
  for (const key of ['tenantId', 'userId', 'roleId', 'solutionId', 'id', 'resourceId', 'preset']) if (body[key] !== undefined) string(body[key], key)
  if (['tenant.create', 'role.create', 'resource.put', 'solution.publish'].includes(command)) string(body.name, '名称')
  if (body.description !== undefined && (typeof body.description !== 'string' || body.description.length > 4000 || body.description.includes('\0'))) bad('资源描述需为不超过 4000 字符的文本。')
  if (command === 'resource.describe') { string(body.id, '资源 ID'); if (body.description === undefined) bad('请提供资源描述。') }
  if (command.endsWith('.status') || command === 'member.update' && body.disabled !== undefined) { if (typeof body.disabled !== 'boolean') bad('状态无效。') }
  for (const key of ['roles', 'resources', 'solutions', 'tools', 'mcps']) if (body[key] !== undefined) identifiers(body[key], key)
  for (const key of ['includeDependencies', 'copyTenantSolutions', 'grantSolution']) if (body[key] !== undefined && typeof body[key] !== 'boolean') bad('方案交付选项无效。')
  for (const [operation, key] of [['tenant.grants', 'resources'], ['tenant.solutions', 'solutions'], ['role.permissions', 'solutions']]) if (command === operation && body[key] === undefined) bad('授权列表不能为空字段。')
  if (command === 'role.permissions') string(body.roleId, '角色')
  if (command === 'role.analytics') { string(body.roleId, '角色'); string(body.solutionVersionId, '方案版本'); identifiers(body.actions, '操作能力') }
  if (command === 'member.update') { string(body.userId, '成员'); if (body.roles === undefined && body.disabled === undefined) bad('请指定成员变更。') }
  if (command === 'member.add') {
    string(body.sourceTenantId, '账号来源租户')
    if (!/^[a-zA-Z0-9_.@-]{3,64}$/.test(body.username ?? '')) bad('账号需为 3–64 位字母、数字或 _.@-。')
  }
  if (command === 'solution.publish') { string(body.preset, '预设'); if (body.scope !== undefined && !['platform', 'tenant'].includes(body.scope)) bad('方案范围无效。'); if (body.instructions !== undefined && (typeof body.instructions !== 'string' || body.instructions.length > 16000)) bad('方案指令过长。') }
  if (body.headers !== undefined) headers(body.headers)
  if (body.userIdentity !== undefined && typeof body.userIdentity !== 'boolean') bad('用户身份传递选项无效。')
  if (command.startsWith('mcp.')) {
    if (body.scope !== undefined && !['platform', 'tenant'].includes(body.scope)) bad('配置范围无效。')
    if (command === 'mcp.status') { string(body.id, 'MCP'); if (typeof body.disabled !== 'boolean') bad('状态无效。') }
    else {
      string(body.name, '名称'); string(body.url, 'MCP 地址', 2048); if (!/^[A-Za-z0-9_-]{1,32}$/.test(body.serverName ?? '')) bad('MCP 名称无效。')
      let url; try { url = new URL(body.url) } catch { bad('MCP 地址无效。') }
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.hash) bad('MCP 地址无效。')
      if (!['streamable-http', 'sse'].includes(body.transport)) bad('MCP 传输类型无效。')
    }
  }
  if (command === 'binding.put') { string(body.resourceId, 'MCP'); if (body.credential !== undefined && (typeof body.credential !== 'string' || body.credential.length > 8192 || /[\r\n\u0000]/.test(body.credential))) bad('凭证无效。') }
  if (command === 'resource.put') {
    string(body.id, '资源 ID'); data(body.config)
    if (body.kind === 'preset') { onlyKeys(body.config, ['presetId']); string(body.config.presetId, '部署预设') }
    else if (body.kind === 'mcp') {
      onlyKeys(body.config, ['serverName', 'url', 'credentialRequired', 'userIdentity'])
      if (!/^[A-Za-z0-9_-]{1,32}$/.test(body.config.serverName ?? '')) bad('MCP 名称无效。')
      let url; try { url = new URL(body.config.url) } catch { bad('MCP 地址无效。') }
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) bad('MCP 地址无效。')
      if (body.config.userIdentity !== undefined && typeof body.config.userIdentity !== 'boolean') bad('用户身份传递选项无效。')
      if (body.config.credentialRequired !== undefined && typeof body.config.credentialRequired !== 'boolean') bad('凭证要求无效。')
    } else if (body.kind === 'tool') {
      onlyKeys(body.config, ['toolName', 'mcpId', 'rawName']); string(body.config.toolName, '工具名称')
      if (body.config.mcpId !== undefined) { string(body.config.mcpId, 'MCP'); string(body.config.rawName, 'MCP 工具名称') }
    } else bad('资源类型无效。')
  }
}

/** Shared authority: authenticated management, encrypted tenant credentials and live invalidation. */
export class AccessControl {
  constructor(ctx, key) { this.ctx = ctx; this.store = ctx.goociStore; this.auth = ctx.goociAuth; this.key = key; this.epoch = 0; this.listeners = new Set() }
  static async open(ctx) {
    const root = join(ctx.profileContext.home, 'gooci'); await mkdir(root, { recursive: true, mode: 0o700 })
    const path = join(root, 'credential.key')
    try { await writeFile(path, randomBytes(32), { flag: 'wx', mode: 0o600 }) } catch (error) { if (error.code !== 'EEXIST') throw error }
    const info = await lstat(path)
    if (!info.isFile() || info.isSymbolicLink() || info.nlink !== 1 || info.size !== 32 || (info.mode & 0o077)) throw new Error('Tenant credential key must be a private 32-byte regular file')
    return new AccessControl(ctx, await readFile(path))
  }
  encrypt(value) {
    if (!value) return null
    const iv = randomBytes(12), cipher = createCipheriv('aes-256-gcm', this.key, iv)
    return Buffer.concat([iv, cipher.update(value, 'utf8'), cipher.final(), cipher.getAuthTag()]).toString('base64')
  }
  decrypt(value) {
    if (!value) return undefined
    const bytes = Buffer.from(value, 'base64'), cipher = createDecipheriv('aes-256-gcm', this.key, bytes.subarray(0, 12))
    cipher.setAuthTag(bytes.subarray(-16)); return Buffer.concat([cipher.update(bytes.subarray(12, -16)), cipher.final()]).toString('utf8')
  }
  changed() { this.epoch++; for (const listener of this.listeners) listener() }
  subscribe(listener) { this.listeners.add(listener); return () => this.listeners.delete(listener) }
  async snapshot(principal) { return this.store.accessSnapshot(principal) }
  async template(presetId) {
    let document
    try { document = await this.ctx.get('agentPresets').readDocument(presetId) }
    catch (error) { if (error.code === 'agent-preset/not-found') throw new HttpError(400, 'PRESET_UNAVAILABLE', '部署中没有此预设。'); throw error }
    // Parse only the deployment-owned declaration using DSH's native YAML dialect.
    const plugins = load(document.content, { schema: entryListSchema })
    const inspect = rows => {
      for (const row of rows) {
        if (row.name === '@deepseek-ai/dsh-mcp-client') throw new HttpError(400, 'MCP_MANIFEST_REQUIRED', '预设中的 MCP 需单独登记并加入方案清单。')
        if (row.group) inspect(row.config)
      }
    }
    inspect(plugins)
    return JSON.parse(JSON.stringify({ id: presetId, name: document.name, description: document.description, plugins }))
  }
  async write(principal, command, body) {
    if (this.ctx.get('goociTenancy')?.runtimeMode !== 'single') throw new HttpError(503, 'SINGLE_MODE_REQUIRED', '租户资源授权需要单进程运行模式。')
    validate(command, body)
    const input = { ...body }
    if (input.description !== undefined) input.description = input.description.trim()
    // Check authority before password hashing, template loading or credential handling.
    if (['tenant.create', 'tenant.status', 'resource.put', 'resource.describe', 'resource.status', 'tenant.grants', 'tenant.solutions'].includes(command)) await this.store.rbacRead(principal, 'platform')
    else if (command.startsWith('mcp.')) await this.store.mcpAccess(principal, input)
    else await this.store.rbacRead(principal, 'tenant', { tenantId: input.tenantId })
    if (command === 'member.create') {
      const login = credentials(input); input.username = login.username
      input.passwordHash = await this.auth.passwordOperation(() => hashPassword(login.password)); delete input.password
    }
    if (command === 'member.add') input.username = input.username.toLowerCase()
    if (command === 'mcp.save' || command === 'mcp.test') {
      const previous = input.id ? await this.store.mcpAccess(principal, input) : undefined
      const headerValues = input.headers ?? JSON.parse(this.decrypt(previous?.headers) ?? '{}')
      let discovery
      try { discovery = await connectMcp({ ...input, headers: headerValues }) }
      catch { throw new HttpError(400, 'MCP_CONNECTION_FAILED', 'MCP 连接或工具发现失败，请检查地址、传输类型和请求头。') }
      try {
        const tools = discovery.tools.map(tool => ({ name: tool.name, toolName: publicToolName(input.serverName, tool.name), description: typeof tool.description === 'string' ? tool.description.replaceAll('\0', '').trim().slice(0, 4000) : '' }))
        if (command === 'mcp.test') return { connected: true, server: discovery.server, tools }
        input.discoveredTools = tools
        if (input.headers !== undefined) input.headersSecret = this.encrypt(JSON.stringify(input.headers))
        delete input.headers
      } finally { await discovery.client.close().catch(() => {}) }
    }
    if (command === 'binding.put' && input.headers !== undefined) { input.headersSecret = this.encrypt(JSON.stringify(input.headers)); delete input.headers }
    if (command === 'binding.put' && input.credential !== undefined) input.credential = this.encrypt(input.credential)
    if (command === 'resource.put' && input.kind === 'tool' && input.config.mcpId) {
      const resources = (await this.store.rbacRead(principal, 'platform')).resources
      const mcp = resources.find(row => row.id === input.config.mcpId && row.kind === 'mcp' && !row.disabled)
      if (!mcp) throw new HttpError(400, 'MCP_DEPENDENCY', '所属 MCP 不存在。')
      const toolName = publicToolName(mcp.config.serverName, input.config.rawName)
      if (input.config.toolName !== toolName) throw new HttpError(400, 'MCP_TOOL_IDENTITY', '工具名称与 MCP 及远端工具名称不一致。')
    }
    if (command === 'solution.publish') {
      const snapshot = await this.snapshot(principal)
      const resource = snapshot.resources.find(row => row.id === input.preset && row.kind === 'preset' && !row.disabled)
      if (!resource) throw new HttpError(400, 'RESOURCE_UNAVAILABLE', '预设不可用。')
      input.presetConfig = { ...resource.config, definition: await this.template(resource.config.presetId) }
    }
    const result = await this.store.rbacWrite(principal, command, input)
    this.changed(); return result
  }
  async modelAllowed(principal, sessionId, versionId) {
    try {
      const snapshot = await this.snapshot(principal)
      if (snapshot.platform) return true
      const binding = typeof sessionId === 'string' ? await this.store.nativeSessionBinding(principal, sessionId) : undefined
      const selected = typeof versionId === 'string' && versionId.startsWith('gooci:') ? versionId.slice(6) : binding?.versionId
      if (binding && selected !== binding.versionId) return false
      return snapshot.solutions.some(row => row.available && (!selected || row.id === selected))
    } catch { return false }
  }
  async managementView(principal, kind, options) {
    const result = await this.store.rbacRead(principal, kind, options)
    // Describe configured authentication without sending secret values to the UI.
    // Only a connection's managers may inspect even its header names.
    const platform = (await this.snapshot(principal)).platform
    for (const resource of result.resources.filter(row => row.kind === 'mcp' && (platform || row.tenantId === principal.tenantId))) {
      const saved = await this.store.mcpAccess(principal, { id: resource.id, scope: resource.tenantId ? 'tenant' : 'platform', ...(resource.tenantId ? { tenantId: resource.tenantId } : {}) })
      resource.headerNames = Object.keys(JSON.parse(this.decrypt(saved.headers) ?? '{}'))
      resource.hasHeaders = resource.headerNames.length > 0
    }
    return result
  }
  register() {
    const dispose = []
    const route = (method, pattern, handler) => dispose.push(this.auth.route(method, pattern, async event => {
      try { await handler(event) }
      catch (error) {
        if (error instanceof StoreAccessError) throw new HttpError(error.status, error.code, error.message)
        if (error instanceof StoreConflict) throw new HttpError(409, 'CONFLICT', '账号、名称或关联已存在。')
        throw error
      }
    }))
    route('GET', /^\/gooci\/rbac\/platform$/, async ({ principal, response }) => json(response, 200, await this.managementView(principal, 'platform')))
    route('GET', /^\/gooci\/rbac\/tenant$/, async ({ principal, response, url }) => json(response, 200, await this.managementView(principal, 'tenant', { tenantId: url.searchParams.get('tenantId') ?? undefined })))
    route('GET', /^\/gooci\/rbac\/audit$/, async ({ principal, response, url }) => json(response, 200, await this.store.rbacRead(principal, 'audit', { tenantId: url.searchParams.get('tenantId') ?? undefined })))
    route('GET', /^\/gooci\/rbac\/solutions$/, async ({ principal, response }) => {
      const snapshot = await this.snapshot(principal)
      json(response, 200, { items: snapshot.solutions.map(({ manifest, ...row }) => ({ ...row, preset: manifest.preset, toolCount: manifest.tools.length, mcpCount: manifest.mcps.length, agentPreset: `gooci:${row.id}` })) })
    })
    route('POST', /^\/gooci\/rbac\/selection$/, async ({ principal, request, response }) => {
      if (this.ctx.get('goociTenancy')?.runtimeMode !== 'single') throw new HttpError(503, 'SINGLE_MODE_REQUIRED', '业务方案需要单进程运行模式。')
      const body = await readJson(request, 4096); onlyKeys(body, ['versionId']); string(body.versionId, '方案版本')
      await this.store.setPreferredSolution(principal, body.versionId); this.changed(); json(response, 200, { selected: body.versionId })
    })
    route('POST', /^\/gooci\/rbac\/commands\/([a-z]+\.[a-z]+)$/, async ({ principal, request, response, match }) => json(response, 200, await this.write(principal, match[1], await readJson(request, 65536))))
    return () => dispose.forEach(fn => fn())
  }
}
