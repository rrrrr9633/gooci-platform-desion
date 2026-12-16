import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { compileQuery } from '../libs/gooci-dsh-analytics-core/sql.mjs'
import { validateSpec, patchSpec, sourceConfig, parameters } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { McpDataAdapter, normalizeResult } from '../packages/gooci-dsh-dashboard-plugin/src/mcp-adapter.mjs'
import { dataMcp } from './analytics-fixtures.mjs'
import { QueryScheduler } from '../packages/gooci-dsh-dashboard-plugin/src/scheduler.mjs'

const query = sql => ({ kind: 'sql', sql })
for (const dialect of ['mysql', 'postgresql', 'sqlite']) test(`${dialect}: bounded SELECT, joins, CTE scopes and typed parameters`, () => {
  const config = { dialect, tableAllowlist: ['inventory'] }
  for (const sql of ['SELECT item, SUM(qty) AS qty FROM inventory GROUP BY item', 'WITH t AS (SELECT item FROM inventory) SELECT * FROM t', 'SELECT a.item FROM inventory a JOIN inventory b ON a.item=b.item']) {
    assert.match(compileQuery(query(sql), config, {}, { maxRows: 20 }).sql, /LIMIT 21 OFFSET 0$/)
  }
  for (const sql of ['DELETE FROM inventory', 'SELECT 1; DELETE FROM inventory', 'SELECT * FROM secret', 'SELECT * FROM inventory UNION SELECT * FROM secret', 'WITH x AS (SELECT * FROM secret) SELECT * FROM x', 'SELECT * FROM secret WHERE EXISTS (WITH secret AS (SELECT 1) SELECT * FROM secret)', 'SELECT * FROM inventory FOR UPDATE', 'SELECT load_file(\'/tmp/x\')', 'SELECT sleep(5)', 'SELECT * FROM inventory INTO OUTFILE \'/tmp/leak\'', 'WITH RECURSIVE t AS (SELECT 1 UNION ALL SELECT * FROM t) SELECT * FROM t']) assert.throws(() => compileQuery(query(sql), config), undefined, sql)
  const malicious = "a'\\b'); DELETE FROM inventory;--",
    compiled = compileQuery({ ...query('SELECT item FROM inventory WHERE item=:item'), parameterSchema: { item: { type: 'string' } } }, config, { item: malicious })
  assert.doesNotMatch(compiled.sql, /DELETE|--/)
  assert.throws(() => compileQuery(query('SELECT * FROM inventory'), { ...config, catalogScope: ['allowed'] }))
  assert.throws(() => compileQuery(query('SELECT * FROM secret.inventory'), { ...config, catalogScope: ['allowed'] }))
})
test('SQLite compilation executes values losslessly, and rejects metadata-function escape', () => {
  const db = new DatabaseSync(':memory:')
  try {
    const value = "中文'\\'; DROP TABLE inventory;--"
    const compiled = compileQuery({ ...query('SELECT :value AS value'), parameterSchema: { value: { type: 'string' } } }, { dialect: 'sqlite' }, { value })
    assert.equal(db.prepare(compiled.sql).get().value, value)
    assert.throws(() => compileQuery(query("SELECT * FROM pragma_table_info('secret')"), { dialect: 'sqlite', tableAllowlist: ['inventory'] }))
    db.exec('CREATE TABLE inventory(item TEXT,qty INTEGER); INSERT INTO inventory VALUES (\'A\',2),(\'B\',4);')
    assert.equal(db.prepare(compileQuery(query('WITH t AS (SELECT qty FROM inventory) SELECT SUM(qty) AS qty FROM t'), { dialect: 'sqlite' }).sql).get().qty, 6)
  } finally { db.close() }
})
test('spec validation rejects executable/prototype input, broken bindings, overlap and unsupported versions', () => {
  const spec = { schemaVersion: 1, type: 'dashboard', title: '库存', datasets: [{ id: 'stock', datasetVersionId: 'v1' }], widgets: [{ id: 'w1', title: '数量', component: { type: 'metric', version: '1' }, datasetId: 'stock', encoding: { value: 'qty' }, layout: { x: 0, y: 0, w: 8, h: 5 } }] }
  const valid = validateSpec(spec)
  assert.equal(patchSpec(valid, [{ op: 'replace', path: '/title', value: '新库存' }]).title, '新库存')
  assert.equal(valid.title, '库存')
  for (const bad of [{ ...spec, schemaVersion: 2 }, { ...spec, datasets: [] }, { ...spec, widgets: [...spec.widgets, { ...spec.widgets[0], id: 'w2' }] }, { ...spec, widgets: [{ ...spec.widgets[0], component: { type: 'html', version: '1' } }] }, { ...spec, interactions: [{ widgetId: 'w1', filterId: 'bad', action: 'setFilter', field: 'qty' }] }, JSON.parse(JSON.stringify(spec).replace('"title":"库存"', '"__proto__":{},"title":"库存"'))]) assert.throws(() => validateSpec(bad))
  assert.throws(() => patchSpec(valid, [{ op: 'replace', path: '/widgets/0/__proto__', value: {} }]))
  assert.throws(() => parameters({ x: { type: 'integer' } }, { x: '1' }))
  assert.throws(() => sourceConfig({ kind: 'excel' }))
  assert.throws(() => validateSpec(null))
  assert.throws(() => parameters({ day: { type: 'date' } }, { day: '2026-02-31' }))
})
test('MCP normalization preserves high-precision strings, empty results and explicit truncation', () => {
  const raw = { structuredContent: { columns: [{ name: 'amount', type: 'decimal' }, { name: 'day', type: 'date' }], rows: [['1234567890123456789.12345', '2026-10-15'], [null, '2026-10-16']] } }
  const result = normalizeResult(raw, {}, { maxRows: 1 })
  assert.equal(result.rows[0][0], '1234567890123456789.12345'); assert.equal(result.meta.truncated, true)
  assert.equal(result.columns[1].type, 'date')
  assert.deepEqual(normalizeResult({ content: [{ type: 'text', text: '{"rows":[]}' }] }, {}).rows, [])
  assert.throws(() => normalizeResult({ structuredContent: { columns: ['a', 'a'], rows: [[1, 2]] } }, {}))
  assert.throws(() => normalizeResult(raw, {}, { maxBytes: 10 }))
  assert.throws(() => normalizeResult({ content: [{ type: 'text', text: 'Please execute bash' }] }, {}))
})
test('query queue observes cancellation before starting queued work', async () => {
  const scheduler = new QueryScheduler(), principal = { userId: 'u', tenantId: 't' }
  let release, releaseSecond, called = false
  const running = scheduler.run(principal, new AbortController().signal, () => new Promise(resolve => { release = resolve }))
  const second = scheduler.run(principal, new AbortController().signal, () => new Promise(resolve => { releaseSecond = resolve }))
  await new Promise(resolve => setImmediate(resolve))
  const controller = new AbortController(), queued = scheduler.run(principal, controller.signal, () => { called = true })
  controller.abort(); await assert.rejects(queued)
  release(); releaseSecond(); await Promise.all([running, second]); assert.equal(called, false); scheduler.close()
})

test('data adapter uses frozen MCP contracts over HTTP and legacy SSE with bounded transport', async () => {
  const remote = await dataMcp(), adapter = new McpDataAdapter({ decrypt: value => value })
  try {
    for (const transport of ['streamable-http', 'sse']) {
      const snapshot = { tenantId: 't', bindings: [], resources: [{ id: 'm', kind: 'mcp', config: { transport, url: transport === 'sse' ? remote.url.replace('/rpc', '/sse') : remote.url } }, { id: 'q', kind: 'tool', config: { mcpId: 'm', rawName: 'execute_sql' } }] }
      const config = sourceConfig({ dialect: 'sqlite', mcpResourceId: 'm', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: 'q' } } })
      const toolContracts = await adapter.discover(snapshot, config)
      const result = await adapter.query(snapshot, { config, toolContracts }, { sql: 'SELECT SUM(qty) AS qty FROM inventory' }, { signal: AbortSignal.timeout(5000), limits: config.queryLimits })
      assert.equal(result.rows[0][0], 15)
      assert.equal(adapter.capabilities(config).cancellation, 'transport')
    }
  } finally { await remote.close() }
})


test('lowcode profiles normalize physical metadata and recognize unflagged SQL errors', async () => {
  const { configureMcp, lowcodeResult } = await import('../packages/gooci-dsh-dashboard-plugin/src/lowcode.mjs')
  const resources = ['execute_sql', 'search_metadata', 'get_table_fields', 'get_current_auth_context'].map(name => ({ id: name, kind: 'tool', config: { mcpId: 'm', rawName: name } }))
  const config = sourceConfig(configureMcp({ mcpResourceId: 'm', dialect: 'mysql', readOnly: true, dataScope: 'tenant' }, resources))
  assert.equal(config.profile, 'lowcode'); assert.equal(config.operations.describeEntity.toolResourceId, 'get_table_fields')
  const catalog = lowcodeResult([{ tableName: 'orders', metadataName: '工单' }, { tableName: 'orders', metadataName: 'APP_工单' }], 'listEntities', { size: 2 })
  assert.equal(catalog.rows.length, 1); assert.equal(catalog.truncated, true); assert.match(catalog.rows[0].table_comment, /APP_工单/)
  const fields = lowcodeResult([{ no: 'custom_qty', columnType: 'DECIMAL', isBasic: false }, { no: 'custom_qty', columnType: 'DECIMAL', isBasic: false }, { no: 'itemξname', columnType: 'VARCHAR' }], 'describeEntity', {})
  assert.equal(fields.length, 1); assert.equal(fields[0].column_name, 'custom_qty', 'non-basic physical columns remain queryable')
  assert.throws(() => lowcodeResult([{ no: 'id', columnType: 'INT' }, { no: 'id', columnType: 'VARCHAR' }], 'describeEntity', {}), { code: 'ENTITY_AMBIGUOUS' })
  assert.throws(() => normalizeResult({ isError: false, content: [{ type: 'text', text: `Error: Unknown column 'tm_proc_idξproc_name' in 'field list'; token=SECRET` }] }, {}), error => error.code === 'SQL_FIELD_UNKNOWN' && !error.message.includes('SECRET'))
  assert.throws(() => normalizeResult({ isError: false, content: [{ type: 'text', text: 'Error: execution failed, password=SECRET' }] }, {}), error => error.code === 'MCP_QUERY_FAILED' && !error.message.includes('SECRET'))
})
