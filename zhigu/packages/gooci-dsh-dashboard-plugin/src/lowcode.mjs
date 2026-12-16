import { fail } from '@gooci/dsh-analytics-core'

// Use physical metadata, never the display-only relation columns in get_table_schema.
export function configureMcp(input, resources) {
  const config = structuredClone(input)
  const tools = resources.filter(r => r.kind === 'tool' && !r.disabled && r.config.mcpId === config.mcpResourceId)
  const named = name => tools.find(r => r.config.rawName === name)
  const recognized = ['execute_sql', 'search_metadata', 'get_table_fields', 'get_current_auth_context'].every(named)
  const profile = config.profile ?? (recognized ? 'lowcode' : 'generic')
  if (!['lowcode', 'generic'].includes(profile)) fail('INVALID_MAPPING', '数据源适配类型无效。')
  config.profile = profile
  if (profile === 'lowcode') {
    if (!recognized) fail('MCP_MAPPING', '低代码适配需要 execute_sql、search_metadata、get_table_fields 和 get_current_auth_context 工具。')
    config.operations = {
      executeQuery: { toolResourceId: named('execute_sql').id, sqlArgument: 'sql', args: {} },
      listEntities: { toolResourceId: named('search_metadata').id, args: { size: 500 } },
      describeEntity: { toolResourceId: named('get_table_fields').id, entityArgument: 'tableName', args: { databaseType: config.dialect === 'postgresql' ? '15' : '10' } },
      authContext: { toolResourceId: named('get_current_auth_context').id, args: {} },
    }
  }
  return config
}

export function lowcodeResult(value, operation, args) {
  if (operation === 'authContext') {
    if (!value || typeof value !== 'object' || Array.isArray(value) || typeof value.tenantId !== 'string' || typeof value.readOnly !== 'boolean') fail('AUTH_CONTEXT_INVALID', '低代码 MCP 未返回有效的租户和只读状态。')
    return [{ tenantId: value.tenantId, readOnly: value.readOnly, ...(typeof value.userId === 'string' ? { userId: value.userId } : {}) }]
  }
  if (!Array.isArray(value)) fail('RESULT_SCHEMA', '低代码 MCP 应返回 JSON 数组。')
  if (operation === 'listEntities') {
    const entities = new Map()
    for (const row of value) {
      if (typeof row.tableName !== 'string' || !/^[\p{L}\p{N}_$]+$/u.test(row.tableName)) fail('RESULT_SCHEMA', '低代码目录缺少有效物理表名。')
      const previous = entities.get(row.tableName)
      const label = [row.metadataName, row.remark].filter(v => typeof v === 'string' && v).join(' · ')
      entities.set(row.tableName, { table_name: row.tableName, table_comment: previous ? [...new Set([previous.table_comment, label])].filter(Boolean).join(' / ') : label, table_type: 'table' })
    }
    return { rows: [...entities.values()], truncated: value.length >= (args.size ?? 20) }
  }
  if (operation === 'describeEntity') {
    const fields = new Map()
    for (const row of value) {
      const name = row.no ?? row.name
      if (typeof name !== 'string') fail('RESULT_SCHEMA', '低代码字段缺少物理名称。')
      if (name.includes('ξ')) continue
      if (!/^[\p{L}\p{N}_$]+$/u.test(name)) fail('RESULT_SCHEMA', '低代码物理字段名称无效。')
      const field = { column_name: name, data_type: row.columnType ?? row.dataType ?? 'unknown', is_nullable: row.isRequired ? 'NO' : 'YES', column_comment: row.comment ?? '', is_primary: row.columnKey === true }
      const previous = fields.get(name)
      if (previous && (previous.data_type !== field.data_type || previous.is_nullable !== field.is_nullable)) fail('ENTITY_AMBIGUOUS', '同名物理字段定义冲突，请检查上游数据库范围。')
      fields.set(name, field)
    }
    return [...fields.values()]
  }
  return value
}
