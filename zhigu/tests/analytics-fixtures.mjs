import { createServer } from 'node:http'
import { randomUUID } from 'node:crypto'
import { DatabaseSync } from 'node:sqlite'

export async function dataMcp({ lowcode = false } = {}) {
  const calls = [], databases = new Map(), channels = new Map(), state = { delay: 0, schema: 1, empty: false, readOnly: false, catalogError: false, fieldError: false }
  const server = createServer(async (request, response) => {
    const url = new URL(request.url, 'http://localhost')
    if (url.pathname === '/sse' && request.method === 'GET') { const id = randomUUID(); channels.set(id, response); response.writeHead(200, { 'content-type': 'text/event-stream' }); response.write(`event: endpoint\ndata: /messages?sessionId=${id}\n\n`); response.on('close', () => channels.delete(id)); return }
    if (request.method !== 'POST') { response.writeHead(405).end(); return }
    let raw = ''; for await (const chunk of request) raw += chunk
    const message = JSON.parse(raw)
    if (message.id === undefined) { response.writeHead(202).end(); return }
    let result
    if (message.method === 'initialize') result = { protocolVersion: '2024-11-05', capabilities: { tools: {} }, serverInfo: { name: 'analytics-fixture', version: '1' } }
    else if (message.method === 'tools/list') result = { tools: [{ name: 'execute_sql', description: '只读 SQL 查询', inputSchema: { type: 'object', properties: { sql: { type: 'string' }, ...(state.schema === 2 ? { changed: { type: 'string' } } : {}) }, required: ['sql'], additionalProperties: false } }, ...(lowcode ? [
      { name: 'get_current_auth_context', inputSchema: { type: 'object', properties: {} } },
      { name: 'search_metadata', inputSchema: { type: 'object', properties: { metadataName: { type: 'string' }, tableName: { type: 'string' }, size: { type: 'integer' } } } },
      { name: 'get_table_fields', inputSchema: { type: 'object', properties: { tableName: { type: 'string' }, databaseType: { type: 'string' }, databaseName: { type: 'string' } }, required: ['tableName'] } },
      { name: 'get_table_schema', inputSchema: { type: 'object', properties: { tableName: { type: 'string' } }, required: ['tableName'] } },
    ] : [])] }
    else if (message.method === 'tools/call') {
      calls.push({ ...message.params, headers: request.headers })
      if (state.delay) await new Promise(resolve => setTimeout(resolve, state.delay))
      const tenant = request.headers['x-gooci-tenant'] ?? 'unbound'
      if (!databases.has(tenant)) { const db = new DatabaseSync(':memory:'); db.exec("CREATE TABLE inventory(item TEXT,qty INTEGER); INSERT INTO inventory VALUES ('A',10),('B',5);"); databases.set(tenant, db) }
      const reply = value => ({ isError: false, content: [{ type: 'text', text: JSON.stringify(value) }] })
      if (lowcode && message.params.name === 'get_current_auth_context') result = reply({ tenantId: 'SYSTEM', username: 'Client Agent (SYSTEM)', readOnly: state.readOnly })
      else if (lowcode && message.params.name === 'search_metadata') result = state.catalogError ? { isError: false, content: [{ type: 'text', text: 'Error: catalog unavailable' }] } : reply([{ metadataName: '库存', tableName: 'inventory', metadataNo: 'stock', remark: '', id: '734442797754617858' }, { metadataName: 'APP_库存', tableName: 'inventory', metadataNo: 'app_stock', remark: '' }].filter(row => (!message.params.arguments.metadataName || row.metadataName.includes(message.params.arguments.metadataName)) && (!message.params.arguments.tableName || row.tableName === message.params.arguments.tableName)))
      else if (lowcode && message.params.name === 'get_table_fields') result = state.fieldError ? reply([]) : reply([
        { no: 'item', columnType: 'VARCHAR', isRequired: true, comment: '物料', columnKey: true, isBasic: true },
        { no: 'qty', columnType: 'INTEGER', isRequired: false, comment: '数量', columnKey: false, isBasic: true },
        { no: 'qty', columnType: 'INTEGER', isRequired: false, comment: '数量', columnKey: false, isBasic: true },
        { no: 'itemξname', columnType: 'VARCHAR', isBasic: false },
      ])
      else if (lowcode && /SELECT DATABASE\(\) AS gooci_database_name/.test(message.params.arguments.sql ?? '')) result = reply([{ gooci_database_name: 'fixture' }])
      else try {
        if (lowcode && /information_schema|ξ/.test(message.params.arguments.sql)) throw Error("Unknown column 'information_schema.COLUMNS.ts_enter_id'")
        const stmt = databases.get(tenant).prepare(message.params.arguments.sql), rows = stmt.all()
        const columns = stmt.columns().map(c => ({ name: c.name, type: c.name === 'qty' || c.name === 'gooci_connection_test' ? 'integer' : 'string' }))
        result = { content: [{ type: 'text', text: JSON.stringify(lowcode ? state.empty ? [] : rows : { columns, rows: state.empty ? [] : rows }) }] }
      } catch (error) { result = { isError: !lowcode, content: [{ type: 'text', text: lowcode ? 'Error: ' + error.message : error.message }] } }
    } else result = {}
    const payload = JSON.stringify({ jsonrpc: '2.0', id: message.id, result })
    if (url.pathname === '/messages') { channels.get(url.searchParams.get('sessionId'))?.write(`event: message\ndata: ${payload}\n\n`); response.writeHead(202).end() }
    else response.writeHead(200, { 'content-type': 'application/json' }).end(payload)
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}/rpc`, calls, state, close: () => new Promise(resolve => { server.close(() => { for (const db of databases.values()) db.close(); resolve() }); server.closeAllConnections() }) }
}
export function dashboardSpec(datasetVersionId, title = '库存概览') {
  return { schemaVersion: 1, type: 'dashboard', title, datasets: [{ id: 'stock', datasetVersionId }], widgets: [{ id: 'total', title: '总库存', component: { type: 'metric', version: '1' }, datasetId: 'stock', encoding: { value: 'qty' }, layout: { x: 0, y: 0, w: 24, h: 6 } }] }
}
export async function plannedModel(choose) {
  const calls = [], errors = []
  const server = createServer(async (request, response) => {
    let raw = ''; for await (const chunk of request) raw += chunk
    const body = JSON.parse(raw); calls.push(body)
    let tool
    try { tool = await choose(body) } catch (e) { errors.push(e.stack) }
    const events = [ { type: 'message_start', message: { id: randomUUID(), model: body.model, usage: { input_tokens: 5, output_tokens: 0 } } },
      { type: 'content_block_start', index: 0, content_block: tool ? { type: 'tool_use', id: randomUUID(), name: tool.name, input: {} } : { type: 'text', text: '' } },
      { type: 'content_block_delta', index: 0, delta: tool ? { type: 'input_json_delta', partial_json: JSON.stringify({ input: tool.input }) } : { type: 'text_delta', text: '已完成数据分析，请到产物中心预览。' } },
      { type: 'content_block_stop', index: 0 }, { type: 'message_delta', delta: { stop_reason: tool ? 'tool_use' : 'end_turn' }, usage: { output_tokens: 10 } }, { type: 'message_stop' } ]
    response.writeHead(200, { 'content-type': 'text/event-stream' }).end(events.map(e => `event: ${e.type}\ndata: ${JSON.stringify(e)}\n\n`).join(''))
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}`, calls, errors, close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }) }
}
export function modelResults(body) {
  const out = []
  function visit(v) {
    if (typeof v === 'string') { try { const j = JSON.parse(v); if (Object.hasOwn(j, 'result')) out.push(j.result) } catch {} }
    else if (v && typeof v === 'object') for (const child of Object.values(v)) visit(child)
  }
  for (const m of body.messages) if (m.role === 'user') visit(m.content)
  return out
}
