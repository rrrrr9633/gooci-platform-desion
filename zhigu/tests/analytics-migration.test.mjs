import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { SqliteStore } from '../packages/gooci-dsh-storage-sqlite-plugin/src/store.mjs'
import { bootstrapAdmin } from '../packages/gooci-dsh-auth-plugin/src/bootstrap.mjs'
import { CAPABILITIES, sourceConfig } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { dashboardSpec } from './analytics-fixtures.mjs'

test('v8 source registrations migrate into the dashboard without losing versions or reopening revoked access', async () => {
  const root = await mkdtemp(join(tmpdir(), 'gooci-private-sources-')), filename = join(root, 'db.sqlite')
  let store
  try {
    store = await SqliteStore.open(filename)
    await bootstrapAdmin(store, { password: 'migration-test-password' })
    const admin = await store.getPrincipal((await store.getSuperAdmin()).id), tenantId = admin.tenantId
    const mcp = await store.rbacWrite(admin, 'mcp.save', { name: '共享连接', serverName: 'migration', url: 'http://127.0.0.1:1/mcp', transport: 'streamable-http', headersSecret: 'encrypted-header', discoveredTools: [{ name: 'query', toolName: 'mcp__migration__query' }] })
    const config = sourceConfig({ kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } } })
    const sources = [], solutions = []
    for (const name of ['可用数据源', '插件内已停用', '资源已停用', '授权已撤销']) {
      const source = store.analytics.saveSource(admin, undefined, { name, config, toolContracts: {} })
      sources.push(source)
      solutions.push(await store.rbacWrite(admin, 'solution.publish', { name, preset: 'preset:standard', tools: mcp.toolIds, mcps: [mcp.id], analytics: { version: 2, executionMode: 'data-gateway', dataSources: [{ sourceId: source.id, sourceVersionId: source.currentVersionId }], capabilities: CAPABILITIES } }))
    }
    const current = store.analytics.saveSource(admin, undefined, { id: sources[0].id, expectedRevision: sources[0].revision, name: sources[0].name, config, toolContracts: {} })
    store.analytics.sourceStatus(admin, undefined, sources[1].id, true)
    await store.bindNativeSession(admin, 'existing-analysis-session', solutions[0].id)
    const dataset = store.analytics.saveDataset(admin, undefined, { name: '已有数据集', solutionVersionId: solutions[0].id, sourceVersionId: sources[0].currentVersionId, definition: { queryDefinition: { kind: 'sql', sql: 'SELECT 1' } } })
    const artifact = store.analytics.saveArtifact(admin, undefined, { solutionVersionId: solutions[0].id, spec: dashboardSpec(dataset.id) })
    store.analytics.release(admin, undefined, { id: artifact.id, versionId: artifact.version.id, expectedRevision: artifact.artifact.revision, operation: 'publish' })
    const manifests = new Map(store.solutionRows().filter(s => s.manifest.analytics).map(s => [s.id, s.manifest]))

    store.db.exec('DROP TABLE integration_native_bindings; DROP TABLE integration_sessions; DROP TABLE integration_tickets; DROP TABLE external_identities; DROP TABLE integration_clients; ALTER TABLE users DROP COLUMN local_login_enabled;')
    // Recreate the exact deployed v8 relationship: every source has a generic resource and grant.
    store.db.exec(`
      PRAGMA foreign_keys=OFF;
      CREATE TABLE resources_v8 (id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('preset','mcp','tool','data-source')), name TEXT NOT NULL, config TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, description TEXT NOT NULL DEFAULT '', description_manual INTEGER NOT NULL DEFAULT 0);
      INSERT INTO resources_v8 SELECT * FROM resources;
      INSERT INTO resources_v8(id,kind,name,config) SELECT 'source:'||id,'data-source',name,json_object('sourceId',id,'tenantId',tenant_id) FROM analytics_sources;
      DROP TABLE resources;
      ALTER TABLE resources_v8 RENAME TO resources;
      CREATE TABLE analytics_sources_v8 (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), resource_id TEXT NOT NULL UNIQUE REFERENCES resources(id), name TEXT NOT NULL, current_version_id TEXT, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, created_by TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, UNIQUE(tenant_id,id));
      INSERT INTO analytics_sources_v8 SELECT id,tenant_id,'source:'||id,name,current_version_id,disabled,revision,created_by,created_at FROM analytics_sources;
      DROP TABLE analytics_sources;
      ALTER TABLE analytics_sources_v8 RENAME TO analytics_sources;
      INSERT INTO tenant_grants SELECT tenant_id,resource_id FROM analytics_sources;
      PRAGMA user_version=8;
      PRAGMA foreign_keys=ON;
    `)
    for (const [id, original] of manifests) {
      const manifest = structuredClone(original)
      manifest.analytics.version = 1
      manifest.analytics.dataSources = manifest.analytics.dataSources.map(ref => {
        const resourceId = 'source:' + ref.sourceId
        manifest.snapshots[resourceId] = { revision: 1, config: { sourceId: ref.sourceId, tenantId } }
        return { resourceId, sourceVersionId: ref.sourceVersionId }
      })
      store.db.prepare('UPDATE solution_versions SET manifest=? WHERE id=?').run(JSON.stringify(manifest), id)
    }
    store.db.prepare('UPDATE resources SET disabled=1 WHERE id=?').run('source:' + sources[2].id)
    store.db.prepare('UPDATE resources SET description=?,description_manual=1 WHERE id=?').run('已填写的用途说明', 'source:' + sources[0].id)
    store.db.prepare('DELETE FROM tenant_grants WHERE resource_id=?').run('source:' + sources[3].id)
    const protectedTables = ['users', 'memberships', 'sessions', 'roles', 'role_permissions', 'role_solution_capabilities', 'tenant_solutions', 'mcp_connections', 'native_session_bindings', 'analytics_source_versions', 'analytics_datasets', 'analytics_dataset_versions', 'analytics_artifacts', 'analytics_artifact_versions', 'analytics_artifact_bindings', 'analytics_releases']
    const rows = table => store.db.prepare('SELECT * FROM ' + table).all()
    const before = Object.fromEntries(protectedTables.map(table => [table, rows(table)]))
    const genericResources = rows('resources').filter(row => row.kind !== 'data-source')
    const genericGrants = rows('tenant_grants').filter(row => !row.resource_id.startsWith('source:'))
    await store.close(); store = await SqliteStore.open(filename)

    assert.equal(store.db.prepare('PRAGMA user_version').get().user_version, 12)
    assert.deepEqual(store.db.prepare('PRAGMA foreign_key_check').all(), [])
    for (const table of protectedTables) assert.deepEqual(rows(table).map(row => { if (table === 'users') delete row.local_login_enabled; return row }), before[table], table)
    assert.deepEqual(rows('resources'), genericResources)
    assert.deepEqual(rows('tenant_grants'), genericGrants)
    for (const [id, manifest] of manifests) assert.deepEqual(store.solutionRows().find(s => s.id === id).manifest, manifest)
    assert.equal(store.analytics.get('source', tenantId, sources[0].id).resourceId, undefined)
    assert.equal(store.analytics.get('source', tenantId, sources[0].id).description, '已填写的用途说明')
    assert.equal(store.analytics.get('source', tenantId, sources[0].id).currentVersionId, current.currentVersionId)
    assert.deepEqual(sources.map(s => store.analytics.get('source', tenantId, s.id).disabled), [0, 1, 1, 1])
    const snapshot = await store.accessSnapshot(admin)
    assert.deepEqual(solutions.map(s => snapshot.solutions.find(row => row.id === s.id).available), [true, false, false, false])
    await assert.rejects(store.rbacWrite(admin, 'resource.status', { id: 'source:' + sources[0].id, disabled: true }), e => e.code === 'NOT_FOUND')
    const migrated = rows('analytics_sources')
    await store.close(); store = await SqliteStore.open(filename)
    assert.deepEqual(rows('analytics_sources'), migrated, 'migration is idempotent on restart')
  } finally { await store?.close(); await rm(root, { recursive: true, force: true }) }
})
