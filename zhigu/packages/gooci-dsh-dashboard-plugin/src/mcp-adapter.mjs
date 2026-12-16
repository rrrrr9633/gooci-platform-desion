import Ajv from 'ajv'
import { lowcodeResult } from './lowcode.mjs'
import { connectMcp } from '@gooci/dsh-access-control-plugin/mcp'
import { fail, digest } from '@gooci/dsh-analytics-core'

const ajv = new Ajv({ strict: false, allErrors: false, validateFormats: false })
const safePath = (value, path) => {
  if (!path) return value
  for (const key of path.split('.')) { if (['__proto__', 'prototype', 'constructor'].includes(key) || !value || !Object.hasOwn(value, key)) fail('RESULT_SCHEMA', 'MCP 结果路径不存在。'); value = value[key] }
  return value
}
export function toolContract(tool) { return { name: tool.name, inputSchema: tool.inputSchema, ...(tool.outputSchema ? { outputSchema: tool.outputSchema } : {}) } }
export function connectionConfig(authority, snapshot, id, { principal, validation = false } = {}) {
  const resource = snapshot.resources.find(r => r.id === id && r.kind === 'mcp' && !r.disabled)
  if (!resource) fail('SOURCE_UNAVAILABLE', 'MCP 不可用。', 403)
  const binding = snapshot.bindings.find(b => b.resourceId === id)
  const headers = JSON.parse(authority.decrypt(binding?.headers) ?? '{}'), credential = authority.decrypt(binding?.credential)
  let identityHeaders
  if (resource.config.userIdentity) {
    // Only source setup may validate the connection using administrator-saved
    // headers. Business queries must never fall back to that identity.
    if (validation) {
      if (!principal || principal.integration || !snapshot.platform && !snapshot.tenantAdmin) fail('ADMIN_REQUIRED', '仅管理员可验证数据源连接。', 403)
    } else {
      if (!principal?.integration || !authority.integration) fail('MCP_IDENTITY_REQUIRED', '此数据源需要已验证的第三方用户身份，请从 AIOS 等业务系统免登进入。', 403)
      identityHeaders = async () => ({ Authorization: 'Bearer ' + await authority.integration.mcpToken(principal, resource.config.url, id), 'X-Gooci-Tenant': principal.tenantId })
    }
  }
  return { ...resource.config, headers: { ...headers, 'X-Gooci-Tenant': snapshot.tenantId, ...(credential ? { Authorization: 'Bearer ' + credential } : {}) }, identityHeaders }
}
function decoded(result) {
  const message = (result.content ?? []).filter(c => c.type === 'text').map(c => c.text).join('\n')
  if (result.isError || /^\s*(?:Error\b|Exception\b|错误[：:]|执行失败)/i.test(message)) {
    const column = message.match(/Unknown column ['"]([\p{L}\p{N}_$.ξ]{1,128})['"]/u)?.[1]
    if (column) fail('SQL_FIELD_UNKNOWN', `物理字段 ${column} 不存在。请重新读取实体字段；展示关联字段不能直接用于 SQL。`, 422)
    fail('MCP_QUERY_FAILED', 'MCP 返回执行错误。请检查物理字段、查询范围和上游连接；原始诊断未向观看者公开。', 422)
  }
  if (result.structuredContent !== undefined) return result.structuredContent
  const blocks = result.content?.filter(c => c.type === 'text') ?? []
  if (blocks.length !== 1) fail('RESULT_SCHEMA', '需要单个 JSON 文本或结构化结果。')
  try { return JSON.parse(blocks[0].text) } catch { fail('RESULT_SCHEMA', 'MCP 返回内容不是可确定解析的 JSON。') }
}
const typeOf = value => value === null || value === undefined ? null : typeof value === 'boolean' ? 'boolean' : typeof value === 'number' ? Number.isSafeInteger(value) ? 'integer' : 'decimal' : typeof value === 'object' ? 'json' : 'string'
export function normalizeResult(raw, mapping, { maxRows = 5000, maxBytes = 5242880 } = {}) {
  if (Buffer.byteLength(JSON.stringify(raw)) > maxBytes) fail('RESULT_TOO_LARGE', '数据结果超过大小限制，请增加聚合或筛选。', 413)
  const value = decoded(raw)
  let rows = mapping.resultPath ? safePath(value, mapping.resultPath) : Array.isArray(value) ? value : value?.rows ?? value?.data ?? value?.result
  let columns = mapping.columnsPath ? safePath(value, mapping.columnsPath) : value?.columns
  if (!Array.isArray(rows)) fail('RESULT_SCHEMA', 'MCP 返回结果没有行数组，请检查结果映射。')
  const truncated = rows.length > maxRows || value?.truncated === true
  rows = rows.slice(0, maxRows)
  if (columns) {
    if (!Array.isArray(columns) || columns.length > 256) fail('RESULT_SCHEMA', '返回列定义无效。')
    columns = columns.map(c => typeof c === 'string' ? { name: c } : { name: c.name ?? c.field, type: c.type, nullable: c.nullable !== false })
  } else if (rows.length && rows[0] && !Array.isArray(rows[0]) && typeof rows[0] === 'object') columns = Object.keys(rows[0]).map(name => ({ name }))
  else if (!rows.length) columns = []
  else fail('RESULT_SCHEMA', '数组行必须提供列名。')
  if (columns.length > 256) fail('RESULT_SCHEMA', '返回列数超过限制。')
  if (columns.some(c => typeof c.name !== 'string' || !c.name || ['__proto__', 'constructor', 'prototype'].includes(c.name)) || new Set(columns.map(c => c.name)).size !== columns.length) fail('RESULT_SCHEMA', '列名重复或无效。')
  const out = rows.map(row => {
    if (!row || typeof row !== 'object') fail('RESULT_SCHEMA', '数据行必须为对象或数组。')
    if (Array.isArray(row)) { if (row.length !== columns.length) fail('RESULT_SCHEMA', '数据行与列数不一致。'); return row }
    if (Object.keys(row).some(k => !columns.some(c => c.name === k))) fail('RESULT_SCHEMA', '数据行字段与列定义不一致。')
    return columns.map(c => row[c.name] ?? null)
  })
  if (out.some(row => row.some(v => typeof v === 'number' && Math.abs(v) > Number.MAX_SAFE_INTEGER))) fail('RESULT_PRECISION', '数值超过安全精度，请让 MCP 将高精度数值返回为字符串。')
  columns = columns.map((c, i) => {
    const declared = String(c.type ?? '').toLowerCase()
    const inferred = new Set(out.map(r => typeOf(r[i])).filter(Boolean))
    const type = ['string', 'integer', 'decimal', 'boolean', 'date', 'datetime', 'json'].includes(declared) ? declared : /int|number|float|double|numeric|decimal/.test(declared) ? 'decimal' : inferred.size === 1 ? [...inferred][0] : inferred.has('decimal') && inferred.has('integer') && inferred.size === 2 ? 'decimal' : 'string'
    return { name: c.name, type, typeConfidence: declared ? 'declared' : inferred.size ? 'inferred' : 'unknown', nullable: c.nullable !== false || out.some(r => r[i] === null) }
  })
  return { columns, rows: out, meta: { fetchedAt: new Date().toISOString(), rowCount: out.length, truncated, warnings: truncated ? ['结果已截断，请使用聚合或分页。'] : [] } }
}
export class McpDataAdapter {
  kind = 'mcp'
  protocolVersion = 1
  capabilities(config) { return { query: true, listEntities: Boolean(config.operations.listEntities), describeEntity: Boolean(config.operations.describeEntity), cancellation: 'transport' } }
  query(snapshot, sourceVersion, compiled, options) { return this.call(snapshot, sourceVersion, 'executeQuery', { [sourceVersion.config.operations.executeQuery.sqlArgument]: compiled.sql }, options) }
  metadata(snapshot, sourceVersion, operation, request, options) {
    const args = operation === 'describeEntity' ? { [sourceVersion.config.operations.describeEntity.entityArgument]: request.entity } : sourceVersion.config.profile === 'lowcode' && operation === 'listEntities' ? { ...(request.search ? { metadataName: request.search } : {}), ...(request.table ? { tableName: request.table } : {}) } : {}
    return this.call(snapshot, sourceVersion, operation, args, options)
  }
  constructor(authority) { this.authority = authority }
  async discover(snapshot, config, signal, identity) {
    const connection = await connectMcp({ ...connectionConfig(this.authority, snapshot, config.mcpResourceId, identity), signal, maxResponseBytes: 1048576 })
    try {
      const contracts = {}
      for (const [op, mapping] of Object.entries(config.operations)) {
        const resource = snapshot.resources.find(r => r.id === mapping.toolResourceId && r.kind === 'tool' && !r.disabled && r.config.mcpId === config.mcpResourceId)
        const tool = resource && connection.tools.find(t => t.name === resource.config.rawName)
        if (!tool) fail('MCP_MAPPING', `工具映射 ${op} 不可用。`)
        contracts[op] = toolContract(tool)
      }
      return contracts
    } finally { await connection.client.close().catch(() => {}) }
  }
  async call(snapshot, sourceVersion, operation, args, { signal, limits, principal, validation } = {}) {
    signal?.throwIfAborted()
    const config = connectionConfig(this.authority, snapshot, sourceVersion.config.mcpResourceId, { principal, validation })
    if (config.identityHeaders && !sourceVersion.config.operations.authContext) fail('MCP_IDENTITY_UNVERIFIED', '逐用户数据源需要配置身份核对工具。', 403)
    const connection = await connectMcp({ ...config, signal, maxResponseBytes: limits?.maxBytes })
    const cancel = () => { void connection.client.close().catch(() => {}) }
    signal?.addEventListener('abort', cancel, { once: true })
    try {
      const invoke = async (op, args) => {
        signal?.throwIfAborted()
        const mapping = sourceVersion.config.operations[op], expected = sourceVersion.toolContracts[op]
        if (!mapping || !expected) fail('CAPABILITY_UNAVAILABLE', '此数据源未配置该操作。')
        const resource = snapshot.resources.find(r => r.id === mapping.toolResourceId && r.kind === 'tool' && !r.disabled && r.config.mcpId === sourceVersion.config.mcpResourceId)
        if (!resource || resource.config.rawName !== expected.name) fail('MCP_MAPPING_CHANGED', '数据源工具映射已变化，请重新验证。', 409)
        const tool = connection.tools.find(t => t.name === expected.name)
        if (!tool || digest(toolContract(tool)) !== digest(expected)) fail('MCP_SCHEMA_CHANGED', 'MCP 工具契约已变化，请重新验证数据源。', 409)
        const input = { ...mapping.args, ...args }
        if (!ajv.validate(expected.inputSchema, input)) fail('MCP_ARGUMENTS', '查询参数不符合 MCP 工具契约。')
        const result = await connection.client.callTool({ name: expected.name, arguments: input }, { signal, timeout: limits?.timeoutMs ?? 15000, toolDefinition: tool })
        if (expected.outputSchema && result.structuredContent !== undefined && !ajv.validate(expected.outputSchema, result.structuredContent)) fail('RESULT_SCHEMA', 'MCP 结构化结果与声明不一致。')
        if (sourceVersion.config.profile === 'lowcode' && op !== 'executeQuery') return normalizeResult({ structuredContent: lowcodeResult(decoded(result), op, input) }, mapping, limits)
        return normalizeResult(result, mapping, limits)
      }
      if (config.identityHeaders) {
        // Verify the server actually consumed the assertion before reading data.
        // Sending a JWT alone does not prevent a legacy MCP falling back to SYSTEM.
        const context = await invoke('authContext', {})
        const userId = context.rows[0]?.[context.columns.findIndex(c => c.name === 'userId')]
        if (context.rows.length !== 1 || userId !== principal.integration.subject) fail('MCP_IDENTITY_MISMATCH', '上游 MCP 未确认当前 AIOS 用户身份，请管理员检查逐用户鉴权；已拒绝使用系统身份查询。', 403)
        if (operation === 'authContext') return context
      }
      return await invoke(operation, args)
    } finally { signal?.removeEventListener('abort', cancel); await connection.client.close().catch(() => {}) }
  }
}
