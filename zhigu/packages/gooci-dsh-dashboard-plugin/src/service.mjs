import Ajv from 'ajv'
import { TOOL_SCHEMAS } from './tool-schemas.mjs'
import { randomUUID } from 'node:crypto'
import { CAPABILITIES, COMPONENTS, TOOL_NAMES, TOOL_ACTIONS, LIMITS, fail, text, data, digest, sourceConfig, validateSpec, patchSpec, parameters } from '@gooci/dsh-analytics-core'
import { compileQuery } from '@gooci/dsh-analytics-core/sql'
import { configureMcp } from './lowcode.mjs'
import { McpDataAdapter } from './mcp-adapter.mjs'
import { QueryScheduler } from './scheduler.mjs'
import { allows, viewingCapabilities, creationCapabilities } from './application.mjs'

const toolValidators = Object.fromEntries(Object.entries(TOOL_SCHEMAS).map(([name, schema]) => [name, new Ajv({ strict: false }).compile(schema)]))

export class AnalyticsService {
  constructor(authority, repository) {
    this.authority = authority; this.store = authority.store; this.repo = repository
    this.adapters = new Map([['mcp', new McpDataAdapter(authority)]])
    this.scheduler = new QueryScheduler(); this.cache = new Map(); this.shutdown = new AbortController(); this.activeRuns = new Map()
    this.unsubscribe = authority.subscribe(() => this.cache.clear())
  }
  adapter(config) { const adapter = this.adapters.get(config.kind); if (!adapter) fail('CAPABILITY_UNAVAILABLE', '此数据源连接器尚未安装。'); return adapter }
  close() { this.unsubscribe(); this.shutdown.abort(); this.scheduler.close(); this.cache.clear() }
  async management(principal) { return this.store.rbacRead(principal, 'tenant') }
  async authorize(principal, solutionVersionId, action, sourceVersionId) {
    const snapshot = await this.authority.snapshot(principal)
    const solution = snapshot.solutions.find(s => s.id === solutionVersionId)
    if (!solution || solution.tenantId !== principal.tenantId) fail('ANALYTICS_FORBIDDEN', '当前租户没有此分析方案的使用权限。', 403)
    if (!solution.manifest.analytics) fail('ANALYTICS_NOT_BOUND', '当前是普通业务方案。请在「应用 → AI 大屏 → 数据源中心」创建或绑定分析方案后开启新会话。', 403)
    if (!solution.available) fail('DEPENDENCY_REVOKED', '分析方案已停用或数据源、MCP、工具授权已撤销，请管理员检查依赖。', 403)
    if (!solution.capabilities?.includes(action)) fail('ANALYTICS_FORBIDDEN', '角色缺少分析能力：' + action + '。请管理员在 AI 大屏中保存角色授权。', 403)
    let source, sourceVersion
    if (sourceVersionId) {
      sourceVersion = this.repo.require('sourceVersion', principal.tenantId, sourceVersionId)
      source = this.repo.require('source', principal.tenantId, sourceVersion.sourceId)
      if (source.disabled || !solution.manifest.analytics.dataSources.some(s => s.sourceId === source.id && s.sourceVersionId === sourceVersionId)) fail('SOURCE_FORBIDDEN', '数据源版本不在当前方案授权范围内。', 403)
      const config = sourceVersion.config
      if (!solution.manifest.mcps.includes(config.mcpResourceId) || Object.values(config.operations).some(op => !solution.manifest.tools.includes(op.toolResourceId))) fail('DEPENDENCY_REVOKED', '数据源工具依赖不可用。', 403)
    }
    const fingerprint = digest({ revision: snapshot.revision, epoch: this.authority.epoch, capabilities: solution.capabilities, sourceRevision: source?.revision,
      resources: snapshot.resources.filter(r => solution.manifest.mcps.includes(r.id) || solution.manifest.tools.includes(r.id)),
      bindings: snapshot.bindings.filter(b => solution.manifest.mcps.includes(b.resourceId)) })
    return { snapshot, solution, source, sourceVersion, fingerprint }
  }
  async listSources(principal, solutionVersionId, manage = false) {
    if (manage) { await this.management(principal); return this.repo.list('source', principal.tenantId).map(s => ({ ...s, version: this.repo.get('sourceVersion', principal.tenantId, s.currentVersionId) })) }
    const { solution } = await this.authorize(principal, solutionVersionId, 'source:explore')
    return solution.manifest.analytics.dataSources.map(ref => {
      const version = this.repo.require('sourceVersion', principal.tenantId, ref.sourceVersionId), source = this.repo.require('source', principal.tenantId, version.sourceId)
      return { id: source.id, name: source.name, sourceVersionId: version.id, kind: 'mcp', dialect: version.config.dialect, dataScope: version.config.dataScope, profile: version.config.profile, readOnlyMode: version.config.readOnlyMode, catalogScope: version.config.catalogScope, available: !source.disabled }
    })
  }
  async sourceOptions(principal) {
    const view = await this.management(principal), snapshot = await this.authority.snapshot(principal)
    const resources = snapshot.platform ? (await this.store.rbacRead(principal, 'platform')).resources : view.resources
    const mcps = resources.filter(r => r.kind === 'mcp' && !r.disabled && (!r.tenantId || r.tenantId === principal.tenantId))
    return { resources: resources.filter(r => mcps.includes(r) || r.kind === 'tool' && !r.disabled && mcps.some(m => m.id === r.config.mcpId)), platform: snapshot.platform }
  }
  async saveSource(principal, input) {
    const view = await this.management(principal), optionsView = await this.sourceOptions(principal)
    const config = sourceConfig(configureMcp(input.config, optionsView.resources))
    let snapshot = await this.authority.snapshot(principal)
    const dependencies = [config.mcpResourceId, ...Object.values(config.operations).map(op => op.toolResourceId)]
    if (dependencies.some(id => !optionsView.resources.some(r => r.id === id && !r.disabled))) fail('GRANT_CEILING', 'MCP 及映射工具必须先授予当前租户。', 403)
    const adapter = this.adapter(config), signal = AbortSignal.any([this.shutdown.signal, AbortSignal.timeout(45000), ...(input.signal ? [input.signal] : [])])
    const identity = { principal, validation: true }
    const toolContracts = await adapter.discover(snapshot, config, signal, identity), sourceVersion = { config, toolContracts }, options = { signal, limits: config.queryLimits, ...identity }
    const checks = ['工具契约'], warnings = []
    if (snapshot.resources.find(r => r.id === config.mcpResourceId)?.config.userIdentity) warnings.push('本次仅验证管理员连接；运行时仍须核对当前外部用户身份，上游身份不一致将拒绝查询。')
    let upstreamTenant, upstreamReadOnly
    if (config.operations.authContext) {
      const result = await adapter.metadata(snapshot, sourceVersion, 'authContext', {}, options)
      const context = Object.fromEntries(result.columns.map((c, i) => [c.name, result.rows[0]?.[i]]))
      upstreamTenant = context.tenantId; upstreamReadOnly = context.readOnly
      if (config.readOnlyMode === 'upstream' && upstreamReadOnly !== true) fail('UPSTREAM_NOT_READ_ONLY', 'MCP 鉴权上下文未声明只读。请在上游开启只读，或明确选择「仅本应用网关强制只读」后重新验证；不能将其标记为上游只读。')
      if (upstreamReadOnly !== true) warnings.push('上游未声明只读；本应用通过数据网关限制为只读查询，其他 MCP 使用场景不受此设置约束。')
      checks.push('上游身份')
    }
    if (config.profile === 'lowcode') {
      const database = await adapter.query(snapshot, sourceVersion, { sql: config.dialect === 'postgresql' ? 'SELECT current_schema() AS gooci_database_name' : 'SELECT DATABASE() AS gooci_database_name' }, options)
      const name = database.rows[0]?.[database.columns.findIndex(c => c.name === 'gooci_database_name')]
      if (typeof name !== 'string' || !name || name.length > 256) fail('DATABASE_SCOPE_REQUIRED', '无法确定 SQL 当前数据库，不能安全匹配低代码物理字段。请检查上游默认数据库。')
      config.operations.describeEntity.args.databaseName = name
      checks.push('数据库范围')
    }
    const result = await adapter.query(snapshot, sourceVersion, { sql: 'SELECT 1 AS gooci_connection_test' }, options)
    if (!result.columns.length || result.meta.truncated) fail('RESULT_SCHEMA', '连接测试没有返回可验证的表格结果。')
    checks.push('只读查询')
    if (config.operations.listEntities) {
      const catalog = await adapter.metadata(snapshot, sourceVersion, 'listEntities', {}, options)
      checks.push('实体目录')
      const nameIndex = catalog.columns.findIndex(c => ['table_name', 'name'].includes(c.name))
      if (catalog.rows.length && nameIndex < 0) fail('RESULT_SCHEMA', '实体目录缺少 table_name / name 字段，请检查映射。')
      const entity = catalog.rows.find(row => !config.tableAllowlist.length || config.tableAllowlist.includes(row[nameIndex]))?.[nameIndex]
      if (catalog.meta.truncated) warnings.push('实体目录已达到返回上限，分析时请按业务名称搜索。')
      if (entity && config.operations.describeEntity) {
        const fields = await adapter.metadata(snapshot, sourceVersion, 'describeEntity', { entity }, options)
        if (!fields.rows.length) fail('RESULT_SCHEMA', '实体没有可用的物理字段，请检查上游元数据。')
        checks.push('物理字段')
      } else if (!entity) warnings.push('当前范围没有可用实体，请检查上游租户、元数据和表范围。')
    }
    config.validation = { checkedAt: Date.now(), checks, warnings, ...(upstreamTenant === undefined ? {} : { upstreamTenant, upstreamReadOnly }) }
    signal.throwIfAborted()
    if ((await this.authority.snapshot(principal)).revision !== snapshot.revision) fail('AUTHORIZATION_CHANGED', '验证期间连接或授权已变更，请重新验证数据源。', 409)
    if (snapshot.platform && dependencies.some(id => !view.resources.some(r => r.id === id))) {
      await this.authority.write(principal, 'tenant.grants', { tenantId: principal.tenantId, resources: [...new Set([...view.resources.map(r => r.id), ...dependencies])] })
      snapshot = await this.authority.snapshot(principal)
    }
    const saved = this.repo.saveSource(principal, snapshot.revision, { ...input, name: text(input.name, '数据源名称', 120), config, toolContracts })
    this.authority.changed(); return saved
  }
  async sourceStatus(principal, id, disabled) {
    await this.management(principal); if (typeof disabled !== 'boolean') fail('INVALID_BODY', '状态无效。')
    const snapshot = await this.authority.snapshot(principal), value = this.repo.sourceStatus(principal, snapshot.revision, id, disabled); this.authority.changed(); return value
  }
  async createSolution(principal, input) {
    const view = await this.management(principal), source = this.repo.require('source', principal.tenantId, input.sourceId)
    const version = this.repo.require('sourceVersion', principal.tenantId, source.currentVersionId)
    if (source.disabled) fail('SOURCE_UNAVAILABLE', '数据源已停用。')
    const existing = input.solutionId ? view.solutions.filter(s => s.solutionId === input.solutionId && s.tenantId === principal.tenantId).sort((a, b) => b.version - a.version)[0] : undefined
    if (input.solutionId && !existing) fail('SOLUTION_OWNER', '只能绑定当前租户已有的方案。', 403)
    const tools = [...new Set([...TOOL_NAMES.map(t => 'tool:' + t), 'tool:ask_user_question', ...Object.values(version.config.operations).map(op => op.toolResourceId)])]
    const needed = ['preset:standard', version.config.mcpResourceId, ...tools]
    const missing = needed.filter(id => !view.resources.some(r => r.id === id && !r.disabled))
    if (missing.length) {
      const snapshot = await this.authority.snapshot(principal)
      if (!snapshot.platform) fail('GRANT_CEILING', '请超级管理员先授予通用预设和分析工具资源：' + missing.join('、'), 403)
      await this.authority.write(principal, 'tenant.grants', { tenantId: principal.tenantId, resources: [...new Set([...view.resources.map(r => r.id), ...needed])] })
    }
    return this.authority.write(principal, 'solution.publish', { tenantId: principal.tenantId, ...(existing ? { solutionId: existing.solutionId } : {}), name: text(input.name ?? existing?.name ?? '通用数据分析', '方案名称'), preset: 'preset:standard', tools, mcps: [version.config.mcpResourceId], instructions: existing?.manifest.instructions ?? '',
      analytics: { version: 2, executionMode: 'data-gateway', dataSources: [{ sourceId: source.id, sourceVersionId: version.id }], capabilities: CAPABILITIES, components: COMPONENTS.map(type => ({ type, version: '1' })), queryLimits: version.config.queryLimits } })
  }
  async grantRole(principal, input) {
    const view = await this.management(principal), role = view.roles.find(r => r.id === input.roleId)
    if (!role) fail('NOT_FOUND', '角色不存在。', 404)
    return this.authority.write(principal, 'role.analytics', { tenantId: principal.tenantId, roleId: role.id, solutionVersionId: input.solutionVersionId, actions: input.actions, grantSolution: true })
  }
  checkRun(principal, input) {
    if (!input.runId) return
    const run = this.repo.require('run', principal.tenantId, input.runId)
    if (run.ownerId !== principal.userId || run.solutionVersionId !== input.solutionVersionId || input.sessionId && run.sessionId !== input.sessionId || ['cancelled', 'failed'].includes(run.status)) fail('RUN_FORBIDDEN', '分析任务不属于当前会话或已停止。', 403)
  }
  async query(principal, { solutionVersionId, sourceVersionId, queryDefinition, values = {}, operation = 'dataset:author', runId, sessionId, datasetVersionId, artifactVersionId, offset = 0, pageSize, signal, metadata = false }, { saveValidation = false } = {}) {
    const auth = await this.authorize(principal, solutionVersionId, operation, sourceVersionId)
    this.checkRun(principal, { runId, sessionId, solutionVersionId })
    const limits = Object.fromEntries(Object.keys(auth.sourceVersion.config.queryLimits).map(k => [k, Math.min(auth.sourceVersion.config.queryLimits[k], auth.solution.manifest.analytics.queryLimits[k])]))
    if (pageSize !== undefined && (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > 5000)) fail('PARAMETER_INVALID', '分页大小无效。')
    limits.maxRows = Math.min(pageSize ?? limits.maxRows, limits.maxRows)
    const compiled = compileQuery(queryDefinition, metadata ? { ...auth.sourceVersion.config, tableAllowlist: [], catalogScope: [] } : auth.sourceVersion.config, values, { maxRows: limits.maxRows, offset, metadata })
    const key = digest({ tenant: principal.tenantId, user: principal.userId, integration: principal.integration, solutionVersionId, sourceVersionId, datasetVersionId, query: compiled.sql, fingerprint: auth.fingerprint })
    const cacheable = !auth.snapshot.resources.find(r => r.id === auth.sourceVersion.config.mcpResourceId)?.config.userIdentity
    const cached = this.cache.get(key)
    if (cacheable && operation === 'dataset:execute-bound' && cached && cached.expires > Date.now()) return structuredClone(cached.result)
    // Saving a verified design must not be blocked by the previews used to discover it.
    // This flag is internal, never accepted from a tool/HTTP request; all phases still
    // share the repository's per-user 100-query limit over 30 minutes.
    const budgetOperation = operation === 'source:explore' ? 'explore' : saveValidation ? 'save' : 'query'
    if (operation !== 'dataset:execute-bound') this.repo.budget(principal, runId, sessionId ?? solutionVersionId, budgetOperation, budgetOperation === 'query' ? 10 : 20)
    const executionId = randomUUID(), started = Date.now(), record = { executionId, solutionVersionId, sourceVersionId, datasetVersionId, artifactVersionId, budgetKey: runId ?? sessionId ?? solutionVersionId, budgetOperation, operation, status: 'running' }
    this.repo.queryRun(principal, record)
    const controller = new AbortController(), deadline = AbortSignal.any([this.shutdown.signal, AbortSignal.timeout(limits.timeoutMs), controller.signal, ...(signal ? [signal] : [])])
    if (runId) { const set = this.activeRuns.get(runId) ?? new Set(); set.add(controller); this.activeRuns.set(runId, set) }
    try {
      const result = await this.scheduler.run(principal, deadline, async () => {
        const current = await this.authorize(principal, solutionVersionId, operation, sourceVersionId)
        if (current.fingerprint !== auth.fingerprint) fail('AUTHORIZATION_CHANGED', '查询授权或数据源已变更。', 403)
        return this.adapter(current.sourceVersion.config).query(current.snapshot, current.sourceVersion, compiled, { signal: deadline, limits, principal })
      })
      deadline.throwIfAborted()
      const current = await this.authorize(principal, solutionVersionId, operation, sourceVersionId)
      if (current.fingerprint !== auth.fingerprint) fail('AUTHORIZATION_CHANGED', '查询期间权限或数据源已变更。', 403)
      result.meta.executionId = executionId; result.meta.pageSize = limits.maxRows
      this.repo.queryRun(principal, { ...record, status: 'succeeded', durationMs: Date.now() - started, rowCount: result.rows.length, truncated: result.meta.truncated })
      if (cacheable && operation === 'dataset:execute-bound') {
        while (this.cache.size >= 128) this.cache.delete(this.cache.keys().next().value)
        this.cache.set(key, { result: structuredClone(result), expires: Date.now() + 25000 })
      }
      return result
    } catch (error) {
      this.repo.queryRun(principal, { ...record, status: 'failed', durationMs: Date.now() - started, errorCode: error.code ?? (deadline.aborted ? 'QUERY_TIMEOUT' : 'MCP_QUERY_FAILED') })
      if (error.status) throw error
      fail(deadline.aborted ? 'QUERY_TIMEOUT' : 'MCP_QUERY_FAILED', deadline.aborted ? '查询已超时或取消。' : '数据源查询失败，请检查连接和查询定义。', 422)
    } finally { if (runId) { this.activeRuns.get(runId)?.delete(controller); if (!this.activeRuns.get(runId)?.size) this.activeRuns.delete(runId) } }
  }
  async catalog(principal, input) {
    const auth = await this.authorize(principal, input.solutionVersionId, 'source:explore', input.sourceVersionId)
    let result
    if (this.adapter(auth.sourceVersion.config).capabilities(auth.sourceVersion.config).listEntities) result = await this.metadataCall(principal, input, auth, 'listEntities', { search: input.search, table: input.table })
    else {
      const sql = auth.sourceVersion.config.dialect === 'sqlite' ? "SELECT name AS table_name, type AS table_type FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%'" : "SELECT table_schema,table_name,table_type FROM information_schema.tables WHERE table_schema NOT IN ('information_schema','pg_catalog','mysql','performance_schema','sys')"
      result = await this.query(principal, { ...input, queryDefinition: { kind: 'sql', sql }, operation: 'source:explore', metadata: true, pageSize: 500 })
    }
    const objects = result.rows.map(row => Object.fromEntries(result.columns.map((c, i) => [c.name, row[i]])))
      .map(o => ({ schema: o.table_schema ?? o.schema ?? null, name: o.table_name ?? o.name, description: o.table_comment ?? o.description ?? '', type: o.table_type ?? o.type ?? 'table' }))
      .filter(o => typeof o.name === 'string' && (!auth.sourceVersion.config.catalogScope.length || !o.schema || auth.sourceVersion.config.catalogScope.includes(o.schema)) && (!auth.sourceVersion.config.tableAllowlist.length || auth.sourceVersion.config.tableAllowlist.includes(o.name) || auth.sourceVersion.config.tableAllowlist.includes(`${o.schema}.${o.name}`)))
    const snapshotId = this.repo.metadata(principal, input.sourceVersionId, { entities: objects, schemaHash: digest(objects), observedAt: Date.now() })
    return { items: objects.filter(o => !input.search || JSON.stringify(o).toLowerCase().includes(String(input.search).toLowerCase())), metadataSnapshotId: snapshotId, truncated: result.meta.truncated }
  }
  async metadataCall(principal, input, auth, operation, args) {
    this.checkRun(principal, input)
    this.repo.budget(principal, input.runId, input.sessionId ?? input.solutionVersionId, 'explore', 20)
    const executionId = randomUUID(), record = { executionId, budgetKey: input.runId ?? input.sessionId ?? input.solutionVersionId, budgetOperation: 'explore', operation }
    this.repo.queryRun(principal, { ...record, status: 'running' })
    const controller = new AbortController(), deadline = AbortSignal.any([this.shutdown.signal, controller.signal, AbortSignal.timeout(Math.min(auth.sourceVersion.config.queryLimits.timeoutMs, auth.solution.manifest.analytics.queryLimits.timeoutMs)), ...(input.signal ? [input.signal] : [])])
    if (input.runId) { const set = this.activeRuns.get(input.runId) ?? new Set(); set.add(controller); this.activeRuns.set(input.runId, set) }
    try {
      const result = await this.scheduler.run(principal, deadline, async () => {
        const current = await this.authorize(principal, input.solutionVersionId, 'source:explore', input.sourceVersionId)
        if (current.fingerprint !== auth.fingerprint) fail('AUTHORIZATION_CHANGED', '访问权限已变更。', 403)
        return this.adapter(current.sourceVersion.config).metadata(current.snapshot, current.sourceVersion, operation, args, { principal, signal: deadline, limits: { ...current.sourceVersion.config.queryLimits, maxRows: Math.min(500, current.sourceVersion.config.queryLimits.maxRows, current.solution.manifest.analytics.queryLimits.maxRows), maxBytes: Math.min(current.sourceVersion.config.queryLimits.maxBytes, current.solution.manifest.analytics.queryLimits.maxBytes) } })
      })
      deadline.throwIfAborted()
      const current = await this.authorize(principal, input.solutionVersionId, 'source:explore', input.sourceVersionId)
      if (current.fingerprint !== auth.fingerprint) fail('AUTHORIZATION_CHANGED', '访问权限已变更。', 403)
      this.repo.queryRun(principal, { ...record, status: 'succeeded' }); return result
    } catch (error) {
      this.repo.queryRun(principal, { ...record, status: 'failed', errorCode: error.code ?? (deadline.aborted ? 'QUERY_TIMEOUT' : 'MCP_QUERY_FAILED') })
      if (error.status) throw error
      fail(deadline.aborted ? 'QUERY_TIMEOUT' : 'MCP_QUERY_FAILED', '字典查询失败或已取消，请检查连接配置。', 422)
    } finally { if (input.runId) { this.activeRuns.get(input.runId)?.delete(controller); if (!this.activeRuns.get(input.runId)?.size) this.activeRuns.delete(input.runId) } }
  }
  async describe(principal, input) {
    const auth = await this.authorize(principal, input.solutionVersionId, 'source:explore', input.sourceVersionId), name = text(input.entity, '表名', 256)
    const list = await this.catalog(principal, { ...input, search: undefined, table: auth.sourceVersion.config.profile === 'lowcode' ? name : undefined })
    const matches = list.items.filter(e => e.name === name || `${e.schema}.${e.name}` === name)
    if (matches.length > 1) fail('ENTITY_AMBIGUOUS', '存在同名表，请使用完整的目录和表名。')
    const entity = matches[0]
    if (!entity) fail('ENTITY_FORBIDDEN', '对象不在当前可见目录中。', 403)
    if (this.adapter(auth.sourceVersion.config).capabilities(auth.sourceVersion.config).describeEntity) return this.metadataCall(principal, input, auth, 'describeEntity', { entity: name })
    const sqlite = auth.sourceVersion.config.dialect === 'sqlite'
    const queryDefinition = { kind: 'sql', sql: sqlite ? 'SELECT name AS column_name,type AS data_type FROM pragma_table_info(:tableName)' : 'SELECT column_name,data_type,is_nullable FROM information_schema.columns WHERE table_name=:tableName AND table_schema=:schemaName ORDER BY ordinal_position', parameterSchema: { tableName: { type: 'string' }, ...(!sqlite ? { schemaName: { type: 'string' } } : {}) } }
    return this.query(principal, { ...input, queryDefinition, values: { tableName: entity.name, ...(!sqlite ? { schemaName: entity.schema } : {}) }, metadata: true, operation: 'source:explore', pageSize: 256 })
  }
  async saveDataset(principal, input) {
    const auth = await this.authorize(principal, input.solutionVersionId, 'dataset:author', input.sourceVersionId)
    data(input.queryDefinition); const semantics = data(input.semantics ?? {})
    const result = await this.query(principal, { ...input, queryDefinition: input.queryDefinition, values: input.previewParameters ?? {}, operation: 'dataset:author', metadata: false, pageSize: 50 }, { saveValidation: true })
    if (!result.columns.length) fail('RESULT_SCHEMA', '无法确认空结果的字段结构，请提供能返回列定义的查询。')
    input.signal?.throwIfAborted()
    return this.repo.saveDataset(principal, auth.snapshot.revision, { ...input, name: text(input.name, '数据集名称'), definition: { queryDefinition: input.queryDefinition, outputSchema: result.columns, semantics, validatedAt: Date.now(), contentHash: digest(input.queryDefinition) } })
  }
  async bindings(principal, solutionVersionId, spec, existing = [], action = 'artifact:edit') {
    const auth = await this.authorize(principal, solutionVersionId, action)
    const datasets = []
    for (const b of spec.datasets) {
      const version = this.repo.require('datasetVersion', principal.tenantId, b.datasetVersionId), dataset = this.repo.require('dataset', principal.tenantId, version.datasetId)
      if (dataset.solutionVersionId !== solutionVersionId || action !== 'artifact:view' && dataset.ownerId !== principal.userId && !existing.includes(version.id)) fail('DATASET_FORBIDDEN', '数据集未获授权或属于其他方案。', 403)
      await this.authorize(principal, solutionVersionId, action, version.sourceVersionId)
      const defs = version.queryDefinition.parameterSchema ?? {}
      for (const [name, binding] of Object.entries(b.parameterBindings ?? {})) if (!Object.hasOwn(defs, name) || !spec.filters.some(f => f.id === binding.filterId)) fail('INVALID_BINDING', '筛选与查询参数不匹配。')
      for (const [name, def] of Object.entries(defs)) if (!b.parameterBindings?.[name] && def.default === undefined && def.required !== false) fail('INVALID_BINDING', `参数 ${name} 缺少筛选绑定或默认值。`)
      datasets.push(version)
    }
    if (new Set(datasets.map(d => d.sourceVersionId)).size !== 1) fail('MULTI_SOURCE_UNSUPPORTED', '第一期一个大屏只支持一个数据源版本。')
    for (const w of spec.widgets) {
      if (!auth.solution.manifest.analytics.components.some(c => c.type === w.component.type && c.version === w.component.version)) fail('COMPONENT_FORBIDDEN', '组件不在当前方案范围内。', 403)
      if (w.component.type === 'text') continue
      const dataset = datasets[spec.datasets.findIndex(d => d.id === w.datasetId)]
      const names = dataset.outputSchema.map(c => c.name)
      const fields = [...(w.component.type === 'metric' ? [w.encoding?.value] : w.component.type === 'table' ? [] : [w.encoding?.x, w.encoding?.y]), ...[w.appearance?.targetField, w.appearance?.progressField, w.appearance?.trendField].filter(Boolean), ...(w.appearance?.columns ?? []).map(c => c.field)]
      if (fields.some(f => !names.includes(f))) fail('INVALID_BINDING', '图表字段不在数据集输出中。')
      const measure = dataset.outputSchema.find(c => c.name === (w.component.type === 'metric' ? w.encoding?.value : w.encoding?.y))
      if (w.component.type !== 'table' && !['integer', 'decimal'].includes(measure?.type)) fail('INVALID_BINDING', '指标字段必须是数值类型；请在查询或 MCP 列定义中明确类型。')
      for (const i of spec.interactions.filter(i => i.widgetId === w.id)) if (!names.includes(i.field)) fail('INVALID_BINDING', '交互字段不在数据集中。')
    }
    return { auth, datasets }
  }
  async artifactAccess(principal, id, action, versionId) {
    const artifact = this.repo.require('artifact', principal.tenantId, id)
    if (artifact.lifecycle !== 'active') fail('ARTIFACT_UNAVAILABLE', '产物已归档或删除。', 404)
    const version = this.repo.require('artifactVersion', principal.tenantId, versionId ?? (['view', 'copy'].includes(action) ? artifact.publishedVersionId ?? artifact.draftVersionId : artifact.draftVersionId ?? artifact.publishedVersionId))
    if (version.artifactId !== id) fail('NOT_FOUND', '产物版本不存在。', 404)
    const auth = await this.authorize(principal, version.solutionVersionId, `artifact:${action}`)
    if (!this.repo.canArtifact(principal, artifact, action, auth.snapshot.roleIds)) fail('ARTIFACT_FORBIDDEN', '没有此产物的操作权限。', 403)
    if (['view', 'copy'].includes(action) && version.id !== artifact.publishedVersionId && !(auth.solution.capabilities.includes('artifact:edit') && this.repo.canArtifact(principal, artifact, 'edit', auth.snapshot.roleIds))) fail('DRAFT_FORBIDDEN', '此版本尚未发布。', 403)
    return { ...auth, artifact, version }
  }
  async listArtifacts(principal, options = {}) {
    const snapshot = await this.authority.snapshot(principal)
    return this.repo.list('artifact', principal.tenantId, options).filter(a => {
      if (a.lifecycle === 'deleted' || !this.repo.canArtifact(principal, a, 'view', snapshot.roleIds)) return false
      const version = this.repo.get('artifactVersion', principal.tenantId, a.publishedVersionId ?? a.draftVersionId)
      const solution = snapshot.solutions.find(s => s.id === version?.solutionVersionId)
      return solution && allows(solution, viewingCapabilities) && (a.publishedVersionId || solution.capabilities.includes('artifact:edit') && this.repo.canArtifact(principal, a, 'edit', snapshot.roleIds))
    }).map(a => ({ ...a, title: a.ownerId !== principal.userId && a.publishedVersionId ? this.repo.require('artifactVersion', principal.tenantId, a.publishedVersionId).spec.title : a.title, type: 'dashboard', owned: a.ownerId === principal.userId }))
  }
  async readArtifact(principal, id, versionId, edit = false) {
    const access = await this.artifactAccess(principal, id, edit ? 'edit' : 'view', versionId)
    const result = { artifact: { ...access.artifact, title: access.version.spec.title }, version: access.version, capabilities: access.solution.capabilities.filter(c => !c.startsWith('artifact:') || this.repo.canArtifact(principal, access.artifact, c.slice(9), access.snapshot.roleIds)), url: `/gooci/artifacts/${id}/view` }
    if (result.capabilities.includes('artifact:share')) result.acl = this.repo.acl(principal.tenantId, id)
    if (edit) { result.datasets = access.version.spec.datasets.map(b => this.repo.require('datasetVersion', principal.tenantId, b.datasetVersionId)) }
    return result
  }
  async saveArtifact(principal, input) {
    const auth = await this.authorize(principal, input.solutionVersionId, input.id ? 'artifact:edit' : 'artifact:create')
    let existing = []
    if (input.id) { const old = await this.artifactAccess(principal, input.id, 'edit', input.baseVersionId); if (old.version.solutionVersionId !== input.solutionVersionId) fail('SOLUTION_LOCKED', '不能静默切换产物方案。'); existing = old.version.spec.datasets.map(d => d.datasetVersionId) }
    const spec = validateSpec(input.spec)
    await this.bindings(principal, input.solutionVersionId, spec, existing, input.id ? 'artifact:edit' : 'artifact:create')
    input.signal?.throwIfAborted()
    const result = this.repo.saveArtifact(principal, auth.snapshot.revision, { ...input, spec, metadata: {}, idempotency: input.idempotencyKey ? { key: text(input.idempotencyKey), hash: digest({ spec, solutionVersionId: input.solutionVersionId }) } : undefined })
    return { ...result, url: `/gooci/artifacts/${result.id}/view?versionId=${result.version.id}`, publishedUrl: `/gooci/artifacts/${result.id}/view` }
  }
  async patchArtifact(principal, id, input) {
    const { version } = await this.artifactAccess(principal, id, 'edit', input.baseVersionId)
    return this.saveArtifact(principal, { id, baseVersionId: input.baseVersionId, solutionVersionId: version.solutionVersionId, spec: patchSpec(version.spec, input.changes), signal: input.signal })
  }
  async validateArtifact(principal, id, versionId, publish = false, signal) {
    const access = await this.artifactAccess(principal, id, publish ? 'publish' : 'edit', versionId)
    const { datasets } = await this.bindings(principal, access.version.solutionVersionId, validateSpec(access.version.spec), access.version.spec.datasets.map(d => d.datasetVersionId), publish ? 'artifact:publish' : 'artifact:edit')
    if (publish && datasets.some(d => d.semantics?.confirmed !== true)) fail('SEMANTICS_UNCONFIRMED', '请确认数据集统计口径后发布。')
    for (const [i, dataset] of datasets.entries()) {
      const values = this.filterValues(access.version.spec, access.version.spec.datasets[i], {})
      const result = await this.query(principal, { solutionVersionId: access.version.solutionVersionId, sourceVersionId: dataset.sourceVersionId, datasetVersionId: dataset.id, queryDefinition: dataset.queryDefinition, values, operation: 'dataset:execute-bound', pageSize: 1, signal })
      this.checkOutput(dataset, result)
    }
    const current = await this.artifactAccess(principal, id, publish ? 'publish' : 'edit', versionId)
    if (current.fingerprint !== access.fingerprint || current.artifact.revision !== access.artifact.revision) fail('AUTHORIZATION_CHANGED', '验证期间产物或权限发生变化。', 409)
    return this.repo.validateArtifact(principal, access.version.id, access.fingerprint, { valid: true, datasets: datasets.map(d => d.id), checkedAt: Date.now(), checks: ['spec', 'bindings', 'data', ...(access.version.spec.presentation?.mode === 'code' ? ['javascript-syntax'] : [])], browserVerified: false })
  }
  async publish(principal, id, input, operation = 'publish') {
    if (operation !== 'unpublish') text(input.versionId, '发布版本')
    const access = await this.artifactAccess(principal, id, 'publish', input.versionId)
    if (operation !== 'unpublish') await this.validateArtifact(principal, id, access.version.id, true, input.signal)
    input.signal?.throwIfAborted()
    const result = this.repo.release(principal, access.snapshot.revision, { id, versionId: operation === 'unpublish' ? null : access.version.id, expectedRevision: input.expectedRevision, operation,
      idempotency: input.idempotencyKey ? { key: text(input.idempotencyKey), hash: digest({ id, versionId: access.version.id, operation }) } : undefined })
    this.cache.clear(); return result
  }
  async queryArtifact(principal, id, input) {
    const access = await this.artifactAccess(principal, id, 'view', input.versionId)
    const binding = access.version.spec.datasets.find(d => d.id === input.bindingId)
    if (!binding) fail('INVALID_BINDING', '数据绑定不存在。')
    const dataset = this.repo.require('datasetVersion', principal.tenantId, binding.datasetVersionId)
    const values = this.filterValues(access.version.spec, binding, input.filters ?? {})
    const result = await this.query(principal, { solutionVersionId: access.version.solutionVersionId, sourceVersionId: dataset.sourceVersionId, datasetVersionId: dataset.id, artifactVersionId: access.version.id, queryDefinition: dataset.queryDefinition, values, operation: 'dataset:execute-bound', pageSize: input.pageSize, offset: input.offset ?? 0, signal: input.signal })
    const current = await this.artifactAccess(principal, id, 'view', access.version.id)
    if (current.artifact.revision !== access.artifact.revision) fail('ARTIFACT_CHANGED', '产物或访问范围已更新，请重新加载。', 409)
    this.checkOutput(dataset, result)
    return result
  }
  filterValues(spec, binding, filters) {
    data(filters, 16384)
    if (Object.keys(filters).some(k => !spec.filters.some(f => f.id === k))) fail('PARAMETER_INVALID', '包含未知筛选项。')
    const values = {}
    for (const [name, b] of Object.entries(binding.parameterBindings ?? {})) {
      const filter = spec.filters.find(f => f.id === b.filterId)
      const value = Object.hasOwn(filters, filter.id) ? filters[filter.id] : filter.default
      if (filter.type === 'select' && filter.options && !filter.options.some(o => (typeof o === 'object' ? o.value : o) === value)) fail('PARAMETER_INVALID', '筛选值不在允许范围内。')
      if (value !== undefined) values[name] = value
    }
    return values
  }
  checkOutput(dataset, result) {
    if (!result.rows.length && !result.columns.length) { result.columns = dataset.outputSchema; result.meta.schemaVerified = false; return }
    for (const c of result.columns) if (c.typeConfidence === 'unknown') { const expected = dataset.outputSchema.find(o => o.name === c.name); if (expected) { c.type = expected.type; result.meta.schemaVerified = false } }
    const compatible = (a, b) => a === b || ['integer', 'decimal'].includes(a) && ['integer', 'decimal'].includes(b)
    if (result.columns.length !== dataset.outputSchema.length || result.columns.some((c, i) => c.name !== dataset.outputSchema[i].name || !compatible(c.type, dataset.outputSchema[i].type))) fail('SCHEMA_CHANGED', '数据集输出字段已变化，请重新验证查询。', 409)
  }
  async share(principal, id, input) {
    const access = await this.artifactAccess(principal, id, 'share')
    if (!Array.isArray(input.grants) || input.grants.length > 100) fail('INVALID_ACL', '分享列表无效。')
    const seen = new Set()
    for (const g of input.grants) {
      text(g.subjectId)
      if (!['user', 'role'].includes(g.subjectType) || !Array.isArray(g.actions) || !g.actions.length || new Set(g.actions).size !== g.actions.length || g.actions.some(a => !['view', 'edit', 'publish', 'share', 'copy', 'archive', 'delete'].includes(a) || !access.solution.capabilities.includes('artifact:' + a) || !this.repo.canArtifact(principal, access.artifact, a, access.snapshot.roleIds))) fail('INVALID_ACL', '不能授予自身没有的操作权限。', 403)
      const key = g.subjectType + ':' + g.subjectId; if (seen.has(key)) fail('INVALID_ACL', '分享对象重复。'); seen.add(key)
    }
    const result = this.repo.setAcl(principal, access.snapshot.revision, id, input.expectedRevision, input.grants); this.authority.changed(); return result
  }
  async checkpoint(principal, input) {
    const auth = await this.authorize(principal, input.solutionVersionId, 'source:explore')
    if (!['pending', 'running', 'waiting_input', 'succeeded', 'failed', 'cancelled', 'interrupted'].includes(input.status) || !['understand', 'discover', 'clarify', 'plan', 'query', 'compose', 'validate', 'ready'].includes(input.stage)) fail('INVALID_RUN', '分析阶段无效。')
    return this.repo.saveRun(principal, auth.snapshot.revision, { ...input, checkpoint: data(input.checkpoint ?? {}, 131072) })
  }
  async runTool(principal, solutionVersionId, sessionId, name, input, signal) {
    if (!TOOL_ACTIONS[name]) fail('UNKNOWN_TOOL', '分析工具不存在。')
    await this.authorize(principal, solutionVersionId, TOOL_ACTIONS[name])
    const validate = toolValidators[name]
    if (!validate(input)) fail('INVALID_TOOL_INPUT', '分析工具参数无效：' + (validate.errors?.[0]?.instancePath || '/') + ' ' + (validate.errors?.[0]?.message ?? '请按工具结构填写。'))
    const a = { ...data(input), solutionVersionId, sessionId, signal }
    const run = this.repo.sessionRun(principal, sessionId, solutionVersionId)
    if (name !== 'analysis_checkpoint' && run) { a.runId ??= run.id; this.checkRun(principal, a) }
    if (name.startsWith('artifact_') && a.artifactId) {
      const artifact = this.repo.require('artifact', principal.tenantId, a.artifactId)
      const version = this.repo.require('artifactVersion', principal.tenantId, a.versionId ?? a.baseVersionId ?? artifact.draftVersionId)
      if (version.artifactId !== artifact.id || version.solutionVersionId !== solutionVersionId) fail('SOLUTION_LOCKED', '产物不属于当前会话方案。', 403)
    }
    if (name === 'data_source_list') return this.listSources(principal, solutionVersionId)
    if (name === 'data_catalog_search') return this.catalog(principal, a)
    if (name === 'data_entity_describe') return this.describe(principal, a)
    if (name === 'data_entity_profile') {
      const schema = await this.describe(principal, a)
      // Profiling uses a validated candidate SELECT and a small output budget.
      if (!a.queryDefinition) return schema
      return this.query(principal, { ...a, operation: 'source:explore', metadata: false, values: a.previewParameters, pageSize: 50 })
    }
    if (name === 'analysis_checkpoint') return this.checkpoint(principal, a)
    if (name === 'data_query_preview') return this.query(principal, { ...a, operation: 'dataset:author', metadata: false, values: a.previewParameters ?? a.values ?? {}, pageSize: 50 })
    if (name === 'dataset_save_version') return this.saveDataset(principal, a)
    if (name === 'artifact_create_draft') return this.saveArtifact(principal, { ...a, id: undefined })
    if (name === 'artifact_read') {
      if (a.artifactId) return this.readArtifact(principal, a.artifactId, a.versionId, true)
      const items = []
      for (const artifact of await this.listArtifacts(principal)) {
        if (artifact.lifecycle !== 'active' || !artifact.title.toLowerCase().includes((a.search ?? '').toLowerCase())) continue
        const version = this.repo.require('artifactVersion', principal.tenantId, artifact.draftVersionId)
        if (version.solutionVersionId !== solutionVersionId) continue
        try { await this.artifactAccess(principal, artifact.id, 'edit', version.id) }
        catch (error) { if (error.status === 403 || error.status === 404) continue; throw error }
        items.push({ id: artifact.id, title: version.spec.title, versionId: version.id, version: version.version, updatedAt: artifact.updatedAt })
      }
      items.sort((a, b) => b.updatedAt - a.updatedAt)
      return { items: items.slice(0, 20), total: items.length }
    }
    if (name === 'artifact_patch_draft') return this.patchArtifact(principal, a.artifactId, a)
    if (name === 'artifact_validate') return this.validateArtifact(principal, a.artifactId, a.versionId, false, signal)
    if (name === 'artifact_publish') return this.publish(principal, a.artifactId, a)
  }
  async versions(principal, id) {
    const artifact = this.repo.require('artifact', principal.tenantId, id)
    await this.artifactAccess(principal, id, 'edit', artifact.draftVersionId)
    return this.repo.versions(principal.tenantId, id)
  }
  async copy(principal, id, input) {
    const access = await this.artifactAccess(principal, id, 'copy', input.versionId)
    const auth = await this.authorize(principal, access.version.solutionVersionId, 'artifact:create')
    const spec = validateSpec({ ...access.version.spec, title: input.title ?? access.version.spec.title + ' 副本' })
    await this.bindings(principal, access.version.solutionVersionId, spec, spec.datasets.map(d => d.datasetVersionId), 'artifact:create')
    return this.repo.saveArtifact(principal, auth.snapshot.revision, { spec, solutionVersionId: access.version.solutionVersionId })
  }
  async lifecycle(principal, id, input) {
    if (!['archived', 'deleted'].includes(input.state)) fail('INVALID_STATE', '不支持此产物状态。')
    const access = await this.artifactAccess(principal, id, input.state === 'archived' ? 'archive' : 'delete')
    const result = this.repo.lifecycle(principal, access.snapshot.revision, id, input.expectedRevision, input.state)
    this.authority.changed(); return result
  }
  async runs(principal) {
    const snapshot = await this.authority.snapshot(principal)
    return this.repo.list('run', principal.tenantId).filter(r => r.ownerId === principal.userId && snapshot.solutions.some(s => s.id === r.solutionVersionId && allows(s, creationCapabilities)))
  }
  async run(principal, id) {
    const run = this.repo.require('run', principal.tenantId, id)
    await this.authorize(principal, run.solutionVersionId, 'source:explore')
    if (run.ownerId !== principal.userId) fail('RUN_FORBIDDEN', '分析任务不属于当前用户。', 403)
    return { run, events: this.repo.events(principal.tenantId, id) }
  }
  async cancelRun(principal, id, input) {
    const { run } = await this.run(principal, id)
    const auth = await this.authorize(principal, run.solutionVersionId, 'source:explore')
    const result = this.repo.saveRun(principal, auth.snapshot.revision, { id, expectedRevision: input.expectedRevision, solutionVersionId: run.solutionVersionId, sessionId: run.sessionId, status: 'cancelled', stage: run.stage, checkpoint: { reason: '用户取消' } })
    for (const controller of this.activeRuns.get(id) ?? []) controller.abort()
    return result
  }
}
