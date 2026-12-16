import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { startApp, client } from './helpers.mjs'
import { rpc, success, follow, eventually } from './native-fixtures.mjs'
import { TOOL_NAMES, CAPABILITIES } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { dataMcp, plannedModel, dashboardSpec, modelResults } from './analytics-fixtures.mjs'

const A = '/gooci/analytics/'
test('native AI MCP analysis → dataset → draft → publish/view, tenant ACL, immutable edits, revocation and restart', { timeout: 120000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-analytics-')), password = 'analytics-test-password', remote = await dataMcp(), streams = []
  let app, sourceVersionId, generated, steps = 0
  const model = await plannedModel(body => {
    if (!JSON.stringify(body.messages).includes('USER_ANALYTICS')) return undefined
    const results = modelResults(body), last = results.at(-1)
    const stepsToRun = [
      () => ({ name: 'data_source_list', input: {} }),
      () => ({ name: 'analysis_checkpoint', input: { status: 'running', stage: 'discover', checkpoint: { requirement: '库存概览' } } }),
      () => ({ name: 'data_catalog_search', input: { sourceVersionId } }),
      () => ({ name: 'data_entity_describe', input: { sourceVersionId, entity: 'inventory' } }),
      () => ({ name: 'dataset_save_version', input: { name: '总库存', sourceVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT SUM(qty) AS qty FROM inventory' }, semantics: { description: '库存数量合计', confirmed: true, timezone: 'Asia/Shanghai', grain: '全表' } } }),
      () => ({ name: 'artifact_create_draft', input: { spec: dashboardSpec(last.id), idempotencyKey: 'native-draft' } }),
      () => { generated = last; return { name: 'artifact_validate', input: { artifactId: last.id, versionId: last.version.id } } },
      () => ({ name: 'analysis_checkpoint', input: { id: results.find(r => r.stage === 'discover')?.id, expectedRevision: 1, status: 'succeeded', stage: 'ready', checkpoint: { artifactId: generated.id } } }),
    ]
    return stepsToRun[steps++]?.()
  })
  const ok = async (actor, path, method = 'GET', body) => { const r = await actor.request(path, method, body); assert.equal(r.status, 200, path + '\n' + r.text + '\n' + app.stderr()); return r.body }
  const command = (actor, cmd, b) => ok(actor, '/gooci/rbac/commands/' + cmd, 'POST', b)
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app); await ok(admin, '/auth/login', 'POST', { username: 'admin', password })
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'ANALYTICS_MODEL_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'analytics', name: 'Analytics fixture', maxTokens: 4096 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'analytics', reasoningEffort: 'off' } }))
    const tenantId = (await command(admin, 'tenant.create', { name: '分析租户 A' })).tenantId, otherTenant = (await command(admin, 'tenant.create', { name: '分析租户 B' })).tenantId
    await command(admin, 'member.create', { tenantId, username: 'manager', password, roles: [tenantId + ':admin'] })
    await command(admin, 'member.create', { tenantId: otherTenant, username: 'stranger', password, roles: [otherTenant + ':admin'] })
    const manager = client(app), stranger = client(app)
    await ok(manager, '/auth/login', 'POST', { username: 'manager', tenantId, password }); await ok(stranger, '/auth/login', 'POST', { username: 'stranger', tenantId: otherTenant, password })
    await command(admin, 'tenant.grants', { tenantId, resources: ['preset:standard', 'tool:ask_user_question', ...TOOL_NAMES.map(n => 'tool:' + n)] })
    const mcp = await command(manager, 'mcp.save', { name: '库存 SQL MCP', serverName: 'inventory', url: remote.url, transport: 'streamable-http', headers: { 'X-Data-Secret': 'TENANT_DATA_SECRET' } })
    const config = { kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } }, tableAllowlist: ['inventory'] }
    const source = await ok(manager, A + 'sources', 'POST', { name: '库存数据', config }); sourceVersionId = source.currentVersionId
    assert.equal(source.resourceId, undefined)
    for (const view of [await ok(admin, '/gooci/rbac/platform'), await ok(manager, '/gooci/rbac/tenant')]) {
      assert.ok(view.resources.every(r => ['preset', 'mcp', 'tool'].includes(r.kind)))
      assert.ok(view.resources.some(r => r.id === mcp.id))
      assert.ok(!view.resources.some(r => r.name === '库存数据'))
    }
    assert.equal((await admin.request('/gooci/rbac/commands/resource.status', 'POST', { id: source.id, disabled: true })).status, 404)
    const solution = await ok(manager, A + 'solutions', 'POST', { sourceId: source.id, name: '通用分析' })
    const manifest = (await ok(manager, '/gooci/rbac/tenant')).solutions.find(s => s.id === solution.id).manifest
    const republished = await command(manager, 'solution.publish', { solutionId: solution.solutionId, name: '通用分析新版本', preset: manifest.preset, tools: manifest.tools, mcps: manifest.mcps })
    assert.deepEqual((await ok(manager, '/gooci/rbac/tenant')).solutions.find(s => s.id === republished.id).manifest.analytics, manifest.analytics, 'generic publish preserves analytics extension')
    assert.equal((await manager.request('/gooci/rbac/commands/solution.publish', 'POST', { solutionId: solution.solutionId, name: '移除依赖', preset: manifest.preset, tools: [], mcps: [] })).status, 400)
    assert.deepEqual(manifest.analytics.dataSources, [{ sourceId: source.id, sourceVersionId }])
    assert.ok(!Object.keys(manifest.snapshots).some(id => id.startsWith('source:')))
    assert.equal((await admin.request('/gooci/rbac/commands/tenant.solutions', 'POST', { tenantId: otherTenant, solutions: [solution.id], copyTenantSolutions: true, includeDependencies: true })).status, 403)
    const authorRole = (await command(manager, 'role.create', { name: '分析作者' })).id, viewerRole = (await command(manager, 'role.create', { name: '只读观看' })).id
    assert.equal((await manager.request(A + 'roles', 'POST', { roleId: viewerRole, solutionVersionId: solution.id, actions: ['invalid:capability'] })).status, 403)
    assert.deepEqual((await ok(manager, '/gooci/rbac/tenant')).roles.find(r => r.id === viewerRole).solutions, [], 'failed capability grants do not partially grant scheme access')
    await ok(manager, A + 'roles', 'POST', { roleId: authorRole, solutionVersionId: solution.id, actions: CAPABILITIES })
    await ok(manager, A + 'roles', 'POST', { roleId: viewerRole, solutionVersionId: solution.id, actions: ['artifact:view', 'dataset:execute-bound'] })
    const ownerId = (await command(manager, 'member.create', { username: 'author', password, roles: [authorRole] })).userId
    await command(manager, 'member.create', { username: 'viewer', password, roles: [viewerRole] })
    let author = client(app), viewer = client(app)
    await ok(author, '/auth/login', 'POST', { username: 'author', tenantId, password }); await ok(viewer, '/auth/login', 'POST', { username: 'viewer', tenantId, password })
    assert.equal((await author.request(A + 'sources?manage=true')).status, 403)
    const boot = await ok(author, A + 'bootstrap'); assert.equal(boot.solutions[0].id, solution.id)
    const workspace = success(await rpc(author, 'workspace/initializeDefault')).workspace
    const sessionId = success(await rpc(author, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + solution.id } })).sessionId
    const stream = await follow(app, author, sessionId); streams.push(stream)
    success(await rpc(author, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_ANALYTICS 请生成库存概览；总库存按全表 qty 求和。' }] } }))
    try { await eventually(async () => (await ok(author, A + 'runs')).items.some(r => r.status === 'succeeded'), 20000) }
    catch (e) { throw new Error(e.message + '\n' + JSON.stringify({ steps, errors: model.errors, last: model.calls.at(-1)?.messages?.slice(-5), frames: stream.frames.slice(-4) })) }
    assert.ok(generated?.id)
    const run = (await ok(author, A + 'runs')).items[0]
    assert.equal((await stranger.request(A + 'runs/' + run.id)).status, 404)
    assert.equal((await viewer.request(A + 'sources?solutionVersionId=' + solution.id)).status, 403)
    const checkpoint = await ok(author, A + 'runs/' + run.id); assert.equal(checkpoint.run.artifactId, generated.id)
    assert.ok(model.calls.some(c => JSON.stringify(c.system).includes('通用数据分析')))
    assert.ok(model.calls.filter(c => JSON.stringify(c.messages).includes('USER_ANALYTICS')).every(c => !(c.tools ?? []).some(t => t.name?.startsWith('mcp__'))), 'raw MCP tools never exposed to analysis model')
    assert.ok(remote.calls.every(c => c.headers['x-gooci-tenant'] === tenantId && c.headers['x-data-secret'] === 'TENANT_DATA_SECRET'))
    assert.equal((await stranger.request(A + 'artifacts/' + generated.id)).status, 404)
    assert.equal((await viewer.request(A + 'artifacts/' + generated.id)).status, 403)
    assert.equal((await viewer.request(A + 'preview', 'POST', { solutionVersionId: solution.id, sourceVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT * FROM inventory' } })).status, 403)
    let artifact = (await ok(author, A + 'artifacts/' + generated.id + '?edit=true')).artifact
    artifact = await ok(author, A + `artifacts/${artifact.id}/publish`, 'POST', { versionId: generated.version.id, expectedRevision: artifact.revision, idempotencyKey: 'publish-one' })
    artifact = await ok(author, A + `artifacts/${artifact.id}/share`, 'POST', { expectedRevision: artifact.revision, grants: [{ subjectType: 'role', subjectId: viewerRole, actions: ['view'] }] })
    const displayed = await ok(viewer, A + `artifacts/${artifact.id}`); assert.equal(displayed.datasets, undefined); assert.doesNotMatch(JSON.stringify(displayed), /SELECT|TENANT_DATA_SECRET/)
    assert.ok((await ok(viewer, A + 'artifacts')).items.some(item => item.id === artifact.id))
    const bound = { bindingId: 'stock', filters: {} }
    assert.equal((await ok(viewer, A + `artifacts/${artifact.id}/query`, 'POST', { ...bound, queryDefinition: { sql: 'DELETE FROM inventory' } })).rows[0][0], 15, 'viewer supplied SQL is never used')
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}?edit=true`)).status, 403)
    assert.equal((await viewer.request(`/gooci/artifacts/${artifact.id}/view`)).status, 200)
    const draft = await ok(author, A + `artifacts/${artifact.id}`, 'PATCH', { baseVersionId: generated.version.id, changes: [{ op: 'replace', path: '/title', value: '库存新草稿' }, { op: 'add', path: '/presentation', value: { mode: 'code', html: '<strong id="qty"></strong>', js: 'dashboard.onData(({data})=>{document.getElementById("qty").textContent=dashboard.rows(data.stock)[0]?.qty??"—"})' } }, { op: 'replace', path: '/widgets', value: [] }] })
    assert.ok(draft.url.endsWith('?versionId=' + draft.version.id), 'AI edit links open the new draft instead of the old published version')
    assert.equal((await ok(viewer, A + `artifacts/${artifact.id}`)).version.id, generated.version.id)
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}?versionId=${draft.version.id}`)).status, 403)
    assert.equal((await author.request(A + `artifacts/${artifact.id}`, 'PATCH', { baseVersionId: generated.version.id, changes: [{ op: 'replace', path: '/title', value: '冲突修改' }] })).status, 409)
    assert.equal((await ok(author, A + `artifacts/${artifact.id}/versions`)).items.length, 2)
    await ok(author, A + `artifacts/${artifact.id}/publish`, 'POST', { versionId: draft.version.id, expectedRevision: draft.artifact.revision })
    let latest = await ok(viewer, A + `artifacts/${artifact.id}`); assert.equal(latest.version.id, draft.version.id)
    assert.equal(latest.version.spec.presentation.mode, 'code', 'published code and bindings move together')
    await ok(author, A + `artifacts/${artifact.id}/rollback`, 'POST', { versionId: generated.version.id, expectedRevision: latest.artifact.revision })
    assert.equal((await ok(viewer, A + `artifacts/${artifact.id}`)).version.id, generated.version.id)
    assert.equal((await ok(viewer, A + `artifacts/${artifact.id}`)).version.spec.presentation, undefined, 'rollback restores the original renderer')
    assert.equal((await ok(author, A + `artifacts/${artifact.id}/copy`, 'POST', { versionId: generated.version.id })).artifact.ownerId, ownerId)
    // Exhausting discovery previews must still leave room to save a full dashboard.
    const budgetQuery = { solutionVersionId: solution.id, sourceVersionId, runId: run.id, queryDefinition: { kind: 'sql', sql: 'SELECT SUM(qty) AS qty FROM inventory' } }
    for (let i = 0; i < 10; i++) await ok(author, A + 'preview', 'POST', budgetQuery)
    const exhaustedPreview = await author.request(A + 'preview', 'POST', { ...budgetQuery, saveValidation: true })
    assert.equal(exhaustedPreview.status, 429, 'request input cannot select a different budget phase')
    assert.match(exhaustedPreview.text, /查询预览/)
    for (let i = 0; i < 20; i++) await ok(author, A + 'datasets', 'POST', { ...budgetQuery, name: '预算回归 ' + i })
    const exhaustedSave = await author.request(A + 'datasets', 'POST', { ...budgetQuery, name: '超出保存额度' })
    assert.equal(exhaustedSave.status, 429, '20 saves exhaust the separate limit')
    assert.match(exhaustedSave.text, /数据集保存校验/)
    // A paused source invalidates cached queries too; old artifact/data versions stay intact.
    await ok(manager, A + `sources/${source.id}/status`, 'POST', { disabled: true })
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}/query`, 'POST', bound)).status, 403)
    assert.equal((await ok(manager, '/gooci/rbac/tenant')).resources.find(r => r.id === mcp.id).disabled, false, 'pausing a dashboard source does not pause the shared MCP')
    await ok(manager, A + `sources/${source.id}/status`, 'POST', { disabled: false })
    const granted = (await ok(manager, '/gooci/rbac/tenant')).resources.map(r => r.id)
    await command(admin, 'tenant.grants', { tenantId, resources: granted.filter(id => id !== mcp.id) })
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}/query`, 'POST', bound)).status, 403, 'MCP revocation still blocks private source queries')
    await command(admin, 'tenant.grants', { tenantId, resources: granted })
    // Revoke during an in-flight MCP request: no result is returned.
    remote.state.delay = 250
    const pending = viewer.request(A + `artifacts/${artifact.id}/query`, 'POST', { ...bound, pageSize: 2 })
    await new Promise(resolve => setTimeout(resolve, 80))
    await ok(manager, A + 'roles', 'POST', { roleId: viewerRole, solutionVersionId: solution.id, actions: [] })
    assert.equal((await pending).status, 403); remote.state.delay = 0
    assert.deepEqual((await ok(viewer, A + 'artifacts')).items, [], 'revoked users cannot retain artifact titles through the list endpoint')
    await ok(manager, A + 'roles', 'POST', { roleId: viewerRole, solutionVersionId: solution.id, actions: ['artifact:view', 'dataset:execute-bound'] })
    remote.state.schema = 2
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}/query`, 'POST', { ...bound, pageSize: 3 })).status, 409)
    remote.state.schema = 1
    remote.state.empty = true
    const empty = await ok(viewer, A + `artifacts/${artifact.id}/query`, 'POST', { ...bound, pageSize: 4 }); assert.deepEqual(empty.rows, [])
    remote.state.empty = false
    // Changed connection configuration creates a source version; existing solution remains pinned.
    const source2 = await ok(manager, A + 'sources', 'POST', { id: source.id, expectedRevision: (await ok(manager, A + 'sources?manage=true')).items[0].revision, name: '库存数据 v2', config })
    assert.notEqual(source2.currentVersionId, sourceVersionId)
    assert.equal((await ok(author, A + 'sources?solutionVersionId=' + solution.id)).items[0].sourceVersionId, sourceVersionId)
    for (const s of streams) s.socket.terminate(); streams.length = 0
    await app.close(); app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    author = client(app); viewer = client(app)
    await ok(author, '/auth/login', 'POST', { username: 'author', tenantId, password }); await ok(viewer, '/auth/login', 'POST', { username: 'viewer', tenantId, password })
    assert.equal((await ok(viewer, A + `artifacts/${artifact.id}/query`, 'POST', bound)).rows[0][0], 15)
    latest = await ok(author, A + `artifacts/${artifact.id}`)
    await ok(author, A + `artifacts/${artifact.id}/unpublish`, 'POST', { expectedRevision: latest.artifact.revision })
    assert.equal((await viewer.request(A + `artifacts/${artifact.id}`)).status, 403)
    latest = await ok(author, A + `artifacts/${artifact.id}?edit=true`)
    await ok(author, A + `artifacts/${artifact.id}/lifecycle`, 'POST', { state: 'archived', expectedRevision: latest.artifact.revision })
    assert.equal((await author.request(A + `artifacts/${artifact.id}`)).status, 404)
  } finally { for (const s of streams) s.socket.terminate(); await app?.close(); await model.close(); await remote.close(); await rm(home, { recursive: true, force: true }) }
})
