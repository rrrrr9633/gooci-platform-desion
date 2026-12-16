import sqlParser from 'node-sql-parser'
import { fail, text, parameters } from './index.mjs'

const parser = new sqlParser.Parser()
const dialects = { mysql: 'MySQL', postgresql: 'Postgresql', sqlite: 'Sqlite' }
const functions = new Set('COUNT SUM AVG MIN MAX ROUND ABS CEIL CEILING FLOOR COALESCE NULLIF IFNULL IF UPPER LOWER LENGTH CHAR_LENGTH SUBSTR SUBSTRING TRIM LTRIM RTRIM CONCAT CONCAT_WS DATE DATETIME STRFTIME JULIANDAY DATE_FORMAT DATE_TRUNC DATE_PART EXTRACT YEAR MONTH DAY DAYOFMONTH WEEK WEEKDAY NOW CURRENT_DATE CURRENT_TIMESTAMP DATABASE PRAGMA_TABLE_INFO DATEDIFF TIMESTAMPDIFF REPLACE CAST CONVERT CONVERT_FROM DECODE ROW_NUMBER RANK DENSE_RANK LAG LEAD FIRST_VALUE LAST_VALUE'.split(' '))
function walk(node, fn) { if (!node || typeof node !== 'object') return; fn(node); for (const child of Object.values(node)) if (child && typeof child === 'object') walk(child, fn) }
export function compileQuery(query, config, values = {}, { maxRows = 5000, offset = 0, metadata = false } = {}) {
  if (query.kind !== 'sql' || !dialects[config.dialect] || query.dialect && query.dialect !== config.dialect) fail('INVALID_DIALECT', '查询必须使用数据源的已支持方言。')
  const sql = text(query.sql, 'SQL', 20000), database = dialects[config.dialect]
  let ast
  try { ast = parser.astify(sql, { database }) } catch { fail('QUERY_INVALID', 'SQL 语法未通过当前方言解析，请简化查询或修正字段引用。') }
  if (Array.isArray(ast)) { if (ast.length !== 1) fail('QUERY_FORBIDDEN', '只允许单条只读查询。'); ast = ast[0] }
  if (ast.type !== 'select') fail('QUERY_FORBIDDEN', '只允许只读 SELECT 查询。')
  const bound = parameters(query.parameterSchema ?? {}, values), used = new Set(), tables = []
  // CTE names are lexical: a nested WITH must not authorize a physical table outside it.
  function checkTables(node, scope = new Set()) {
    if (!node || typeof node !== 'object') return
    let visible = scope
    if (node.type === 'select') {
      visible = new Set(scope)
      for (const c of Array.isArray(node.with) ? node.with : []) {
        if (c.recursive) fail('QUERY_FORBIDDEN', '第一期不支持递归查询。')
        checkTables(c.stmt, visible)
        if (c.name?.value) visible.add(c.name.value.toLowerCase())
      }
      for (const ref of Array.isArray(node.from) ? node.from : []) {
        if (!ref.table) continue
        const table = String(ref.table), db = ref.db && String(ref.db)
        if (visible.has(table.toLowerCase()) && !db) continue
        if (config.catalogScope?.length && (!db || !config.catalogScope.includes(db))) fail('QUERY_FORBIDDEN', '查询需要显式引用数据源范围内的目录。')
        if (config.tableAllowlist?.length && !config.tableAllowlist.includes(table) && !config.tableAllowlist.includes(`${db}.${table}`)) fail('QUERY_FORBIDDEN', '查询引用了未授权表。')
        tables.push(db ? `${db}.${table}` : table)
      }
    }
    for (const [key, child] of Object.entries(node)) if (key !== 'with' || node.type !== 'select') checkTables(child, visible)
  }
  checkTables(ast)
  walk(ast, node => {
    if (['insert', 'update', 'delete', 'drop', 'truncate', 'create', 'alter', 'call', 'set', 'execute', 'assign', 'var'].includes(node.type)) fail('QUERY_FORBIDDEN', '查询包含写入或会话操作。')
    if (node.type === 'select' && (node.into?.position || node.locking_read || node.for_update || node.options?.length)) fail('QUERY_FORBIDDEN', '查询不能写入文件、锁定或设置会话选项。')
    if (node.type === 'function' || node.type === 'aggr_func') {
      const parts = typeof node.name === 'string' ? [node.name] : node.name?.name?.map(n => n.value) ?? []
      if (parts.length !== 1 || !functions.has(parts[0].toUpperCase()) || !metadata && parts[0].toUpperCase().startsWith('PRAGMA_') || node.name?.schema) fail('QUERY_FORBIDDEN', `查询包含未允许的函数：${parts.join('.').slice(0,128) || '未知函数'}。请改用已支持的表达式。`)
    }
    if (node.type === 'param') {
      const name = node.value
      if (!Object.hasOwn(bound, name)) fail('PARAMETER_INVALID', `SQL 参数 ${name} 未声明。`)
      used.add(name)
      const value = bound[name]
      let expression
      if (value === null) expression = { type: 'null', value: null }
      else if (typeof value === 'number') expression = { type: 'number', value }
      else if (typeof value === 'boolean') expression = { type: 'bool', value }
      else {
        // Hex encoding is independent of MySQL backslash mode and PostgreSQL string settings.
        const hex = Buffer.from(value, 'utf8').toString('hex')
        const literal = config.dialect === 'mysql' ? `CONVERT(X'${hex}' USING utf8mb4)` : config.dialect === 'sqlite' ? `CAST(X'${hex}' AS TEXT)` : `convert_from(decode('${hex}', 'hex'), 'UTF8')`
        expression = parser.astify(`SELECT ${literal}`, { database }).columns[0].expr
      }
      for (const key of Object.keys(node)) delete node[key]
      Object.assign(node, expression)
    }
  })
  if (Object.keys(bound).some(k => !used.has(k))) fail('PARAMETER_INVALID', '存在未在 SQL 中使用的参数。')
  if (!Number.isInteger(offset) || offset < 0 || offset > 100000 || !Number.isInteger(maxRows) || maxRows < 1 || maxRows > 5000) fail('PARAMETER_INVALID', '分页范围无效。')
  let normalized
  try { normalized = parser.sqlify(ast, { database }) } catch { fail('QUERY_INVALID', '无法安全编译此 SQL。') }
  return { sql: `SELECT * FROM (${normalized}) AS gooci_result LIMIT ${maxRows + 1} OFFSET ${offset}`, tables: [...new Set(tables)], parameters: bound }
}
