import { randomUUID } from 'node:crypto'
import { fail, TOOL_NAMES, digest } from '@gooci/dsh-analytics-core'

export function migrateAnalytics(db) {
  // Foreign keys are disabled by the provider's single migration transaction.
  db.exec(`
    CREATE TABLE resources_v8 (id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('preset','mcp','tool','data-source')), name TEXT NOT NULL, config TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, description TEXT NOT NULL DEFAULT '', description_manual INTEGER NOT NULL DEFAULT 0);
    INSERT INTO resources_v8 SELECT id,kind,name,config,disabled,revision,description,description_manual FROM resources;
    DROP TABLE resources;
    ALTER TABLE resources_v8 RENAME TO resources;
    CREATE TABLE role_solution_capabilities (tenant_id TEXT NOT NULL, role_id TEXT NOT NULL, solution_version_id TEXT NOT NULL REFERENCES solution_versions(id), action TEXT NOT NULL, PRIMARY KEY(tenant_id,role_id,solution_version_id,action), FOREIGN KEY(tenant_id,role_id) REFERENCES roles(tenant_id,id));
    CREATE TABLE analytics_sources (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), resource_id TEXT NOT NULL UNIQUE REFERENCES resources(id), name TEXT NOT NULL, current_version_id TEXT, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, created_by TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, UNIQUE(tenant_id,id));
    CREATE TABLE analytics_source_versions (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, source_id TEXT NOT NULL, version INTEGER NOT NULL, data TEXT NOT NULL, created_at INTEGER NOT NULL, UNIQUE(tenant_id,id), UNIQUE(tenant_id,source_id,version), FOREIGN KEY(tenant_id,source_id) REFERENCES analytics_sources(tenant_id,id));
    CREATE TABLE analytics_metadata (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, source_version_id TEXT NOT NULL, user_id TEXT NOT NULL REFERENCES users(id), data TEXT NOT NULL, created_at INTEGER NOT NULL, FOREIGN KEY(tenant_id,source_version_id) REFERENCES analytics_source_versions(tenant_id,id));
    CREATE TABLE analytics_notes (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, source_version_id TEXT NOT NULL, owner_id TEXT NOT NULL REFERENCES users(id), data TEXT NOT NULL, created_at INTEGER NOT NULL, FOREIGN KEY(tenant_id,source_version_id) REFERENCES analytics_source_versions(tenant_id,id));
    CREATE TABLE analytics_datasets (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), owner_id TEXT NOT NULL REFERENCES users(id), solution_version_id TEXT NOT NULL REFERENCES solution_versions(id), name TEXT NOT NULL, latest_version_id TEXT, created_at INTEGER NOT NULL, UNIQUE(tenant_id,id));
    CREATE TABLE analytics_dataset_versions (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, dataset_id TEXT NOT NULL, source_version_id TEXT NOT NULL, version INTEGER NOT NULL, data TEXT NOT NULL, created_at INTEGER NOT NULL, UNIQUE(tenant_id,id), UNIQUE(tenant_id,dataset_id,version), FOREIGN KEY(tenant_id,dataset_id) REFERENCES analytics_datasets(tenant_id,id), FOREIGN KEY(tenant_id,source_version_id) REFERENCES analytics_source_versions(tenant_id,id));
    CREATE TABLE analytics_artifacts (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), owner_id TEXT NOT NULL REFERENCES users(id), title TEXT NOT NULL, draft_version_id TEXT, published_version_id TEXT, lifecycle TEXT NOT NULL DEFAULT 'active', revision INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, UNIQUE(tenant_id,id));
    CREATE TABLE analytics_artifact_versions (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, artifact_id TEXT NOT NULL, solution_version_id TEXT NOT NULL REFERENCES solution_versions(id), version INTEGER NOT NULL, data TEXT NOT NULL, created_by TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, UNIQUE(tenant_id,id), UNIQUE(tenant_id,artifact_id,version), FOREIGN KEY(tenant_id,artifact_id) REFERENCES analytics_artifacts(tenant_id,id));
    CREATE TABLE analytics_artifact_bindings (tenant_id TEXT NOT NULL, artifact_version_id TEXT NOT NULL, binding_id TEXT NOT NULL, dataset_version_id TEXT NOT NULL, PRIMARY KEY(tenant_id,artifact_version_id,binding_id), FOREIGN KEY(tenant_id,artifact_version_id) REFERENCES analytics_artifact_versions(tenant_id,id), FOREIGN KEY(tenant_id,dataset_version_id) REFERENCES analytics_dataset_versions(tenant_id,id));
    CREATE TABLE analytics_acl (tenant_id TEXT NOT NULL, artifact_id TEXT NOT NULL, subject_type TEXT NOT NULL CHECK(subject_type IN ('user','role')), subject_id TEXT NOT NULL, actions TEXT NOT NULL, PRIMARY KEY(tenant_id,artifact_id,subject_type,subject_id), FOREIGN KEY(tenant_id,artifact_id) REFERENCES analytics_artifacts(tenant_id,id));
    CREATE TABLE analytics_validations (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, artifact_version_id TEXT NOT NULL, fingerprint TEXT NOT NULL, data TEXT NOT NULL, actor_id TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, FOREIGN KEY(tenant_id,artifact_version_id) REFERENCES analytics_artifact_versions(tenant_id,id));
    CREATE TABLE analytics_releases (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL, artifact_id TEXT NOT NULL, artifact_version_id TEXT, previous_version_id TEXT, operation TEXT NOT NULL, actor_id TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, FOREIGN KEY(tenant_id,artifact_id) REFERENCES analytics_artifacts(tenant_id,id), FOREIGN KEY(tenant_id,artifact_version_id) REFERENCES analytics_artifact_versions(tenant_id,id));
    CREATE TABLE analytics_runs (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), owner_id TEXT NOT NULL REFERENCES users(id), solution_version_id TEXT NOT NULL REFERENCES solution_versions(id), session_id TEXT, status TEXT NOT NULL, stage TEXT NOT NULL, data TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, UNIQUE(tenant_id,id));
    CREATE TABLE analytics_events (id INTEGER PRIMARY KEY AUTOINCREMENT, tenant_id TEXT NOT NULL, run_id TEXT NOT NULL, kind TEXT NOT NULL, data TEXT NOT NULL, created_at INTEGER NOT NULL, FOREIGN KEY(tenant_id,run_id) REFERENCES analytics_runs(tenant_id,id));
    CREATE TABLE analytics_query_runs (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), actor_id TEXT NOT NULL REFERENCES users(id), data TEXT NOT NULL, created_at INTEGER NOT NULL);
    CREATE TABLE analytics_operations (tenant_id TEXT NOT NULL, actor_id TEXT NOT NULL REFERENCES users(id), operation TEXT NOT NULL, key TEXT NOT NULL, request_hash TEXT NOT NULL, result TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(tenant_id,actor_id,operation,key));
    CREATE INDEX analytics_artifact_recent ON analytics_artifacts(tenant_id,updated_at);
    CREATE INDEX analytics_acl_subject ON analytics_acl(tenant_id,subject_type,subject_id);
    CREATE INDEX analytics_bindings_dataset ON analytics_artifact_bindings(tenant_id,dataset_version_id);
    CREATE INDEX analytics_metadata_scope ON analytics_metadata(tenant_id,source_version_id,user_id,created_at);
    CREATE INDEX analytics_events_run ON analytics_events(tenant_id,run_id,id);
    CREATE INDEX analytics_queries_time ON analytics_query_runs(tenant_id,created_at);
    PRAGMA user_version=8;
  `)
  const register = db.prepare("INSERT INTO resources(id,kind,name,config,description) VALUES (?,'tool',?,?,?) ON CONFLICT(id) DO UPDATE SET description=CASE WHEN description='' AND description_manual=0 THEN excluded.description ELSE description END")
  for (const name of TOOL_NAMES) register.run(`tool:${name}`, name, JSON.stringify({ toolName: name }), '通用数据分析与大屏产物工具，需显式授权分析方案。')
}

/** Move v8's duplicate resource registrations into the dashboard's own domain. */
export function migratePrivateSources(db) {
  const sources = db.prepare('SELECT id,tenant_id,resource_id FROM analytics_sources').all()
  const byResource = new Map(sources.map(source => [source.resource_id, source]))
  for (const row of db.prepare('SELECT id,owner_tenant,manifest FROM solution_versions').all()) {
    const manifest = JSON.parse(row.manifest)
    if (!manifest.analytics) continue
    manifest.analytics.version = 2
    manifest.analytics.dataSources = manifest.analytics.dataSources.map(ref => {
      const source = byResource.get(ref.resourceId)
      const version = db.prepare('SELECT source_id FROM analytics_source_versions WHERE tenant_id=? AND id=?').get(row.owner_tenant, ref.sourceVersionId)
      if (!source || source.tenant_id !== row.owner_tenant || version?.source_id !== source.id) throw Error('Invalid legacy analytics source binding in solution ' + row.id)
      delete manifest.snapshots?.[ref.resourceId]
      return { sourceId: source.id, sourceVersionId: ref.sourceVersionId }
    })
    db.prepare('UPDATE solution_versions SET manifest=? WHERE id=?').run(JSON.stringify(manifest), row.id)
  }
  db.exec(`
    CREATE TABLE analytics_sources_v9 (id TEXT PRIMARY KEY, tenant_id TEXT NOT NULL REFERENCES tenants(id), name TEXT NOT NULL, current_version_id TEXT, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, created_by TEXT NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL, description TEXT NOT NULL DEFAULT '', UNIQUE(tenant_id,id));
    INSERT INTO analytics_sources_v9
      SELECT s.id,s.tenant_id,s.name,s.current_version_id,
        CASE WHEN s.disabled OR NOT EXISTS (SELECT 1 FROM resources r JOIN tenant_grants g ON g.resource_id=r.id WHERE r.id=s.resource_id AND r.disabled=0 AND g.tenant_id=s.tenant_id) THEN 1 ELSE 0 END,
        s.revision+1,s.created_by,s.created_at,COALESCE((SELECT description FROM resources WHERE id=s.resource_id),'') FROM analytics_sources s;
    DROP TABLE analytics_sources;
    ALTER TABLE analytics_sources_v9 RENAME TO analytics_sources;
    DELETE FROM tenant_resource_bindings WHERE resource_id IN (SELECT id FROM resources WHERE kind='data-source');
    DELETE FROM tenant_grants WHERE resource_id IN (SELECT id FROM resources WHERE kind='data-source');
    CREATE TABLE resources_v9 (id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('preset','mcp','tool')), name TEXT NOT NULL, config TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, description TEXT NOT NULL DEFAULT '', description_manual INTEGER NOT NULL DEFAULT 0);
    INSERT INTO resources_v9 SELECT * FROM resources WHERE kind<>'data-source';
    DROP TABLE resources;
    ALTER TABLE resources_v9 RENAME TO resources;
    UPDATE tenants SET revision=revision+1 WHERE id IN (SELECT tenant_id FROM analytics_sources);
    PRAGMA user_version=9;
  `)
}

const tables = Object.freeze({ source: 'analytics_sources', sourceVersion: 'analytics_source_versions', dataset: 'analytics_datasets', datasetVersion: 'analytics_dataset_versions', artifact: 'analytics_artifacts', artifactVersion: 'analytics_artifact_versions', run: 'analytics_runs' })
function unpack(row) {
  if (!row) return undefined
  const { data, ...cols } = row
  return { ...(data ? JSON.parse(data) : {}), ...Object.fromEntries(Object.entries(cols).map(([k, v]) => [k.replace(/_([a-z])/g, (_, c) => c.toUpperCase()), v])) }
}
export class AnalyticsStore {
  version = 1
  constructor(store) { this.store = store; this.db = store.db; this.db.prepare("UPDATE analytics_runs SET status='interrupted' WHERE status='running'").run() }
  get(kind, tenantId, id) { return unpack(this.db.prepare(`SELECT * FROM ${tables[kind]} WHERE tenant_id=? AND id=?`).get(tenantId, id)) }
  list(kind, tenantId, { limit = 100, offset = 0 } = {}) { return this.db.prepare(`SELECT * FROM ${tables[kind]} WHERE tenant_id=? ORDER BY created_at DESC,id LIMIT ? OFFSET ?`).all(tenantId, Math.min(100, Math.max(1, limit)), Math.max(0, offset)).map(unpack) }
  require(kind, tenantId, id) { const row = this.get(kind, tenantId, id); if (!row) fail('NOT_FOUND', '资源不存在或不可访问。', 404); return row }
  fresh(principal, revision) {
    this.store.actor(principal, principal.tenantId); this.store.tenant(principal.tenantId)
    if (revision !== undefined && this.db.prepare('SELECT revision FROM tenants WHERE id=?').get(principal.tenantId).revision !== revision) fail('AUTHORIZATION_CHANGED', '授权已变更，请重试。', 409)
  }
  audit(principal, action, target, details = {}) { this.db.prepare('INSERT INTO audit_logs(tenant_id,actor_id,action,target,details,created_at) VALUES (?,?,?,?,?,?)').run(principal.tenantId, principal.userId, action, target, JSON.stringify(details), Date.now()) }
  mutation(principal, revision, action, fn, idempotency) {
    return this.store.transaction(() => {
      this.fresh(principal, revision)
      if (idempotency) {
        const previous = this.db.prepare('SELECT request_hash,result FROM analytics_operations WHERE tenant_id=? AND actor_id=? AND operation=? AND key=?').get(principal.tenantId, principal.userId, action, idempotency.key)
        if (previous) { if (previous.request_hash !== idempotency.hash) fail('IDEMPOTENCY_CONFLICT', '此幂等键已用于其他请求。', 409); return JSON.parse(previous.result) }
      }
      const result = fn()
      this.audit(principal, action, result.id ?? result.artifactId ?? null)
      if (idempotency) this.db.prepare('INSERT INTO analytics_operations VALUES (?,?,?,?,?,?,?)').run(principal.tenantId, principal.userId, action, idempotency.key, idempotency.hash, JSON.stringify(result), Date.now())
      return result
    })
  }
  saveSource(principal, snapshotRevision, input) {
    return this.mutation(principal, snapshotRevision, 'analytics.source.save', () => {
      this.store.administrator(principal, principal.tenantId)
      const previous = input.id ? this.require('source', principal.tenantId, input.id) : undefined
      if (previous && previous.revision !== input.expectedRevision) fail('VERSION_CONFLICT', '数据源已更新。', 409)
      const id = previous?.id ?? randomUUID(), now = Date.now(), versionId = randomUUID()
      if (!previous) {
        this.db.prepare('INSERT INTO analytics_sources(id,tenant_id,name,created_by,created_at) VALUES (?,?,?,?,?)').run(id, principal.tenantId, input.name, principal.userId, now)
      }
      const version = this.db.prepare('SELECT COALESCE(MAX(version),0)+1 AS n FROM analytics_source_versions WHERE tenant_id=? AND source_id=?').get(principal.tenantId, id).n
      this.db.prepare('INSERT INTO analytics_source_versions VALUES (?,?,?,?,?,?)').run(versionId, principal.tenantId, id, version, JSON.stringify({ config: input.config, toolContracts: input.toolContracts, testedAt: now }), now)
      this.db.prepare('UPDATE analytics_sources SET name=?,current_version_id=?,revision=revision+1 WHERE tenant_id=? AND id=?').run(input.name, versionId, principal.tenantId, id)
      this.store.bump(principal.tenantId)
      return this.require('source', principal.tenantId, id)
    })
  }
  sourceStatus(principal, revision, id, disabled) {
    return this.mutation(principal, revision, 'analytics.source.status', () => {
      this.store.administrator(principal, principal.tenantId); this.require('source', principal.tenantId, id)
      this.db.prepare('UPDATE analytics_sources SET disabled=?,revision=revision+1 WHERE tenant_id=? AND id=?').run(Number(disabled), principal.tenantId, id)
      this.store.bump(principal.tenantId); return { id, disabled }
    })
  }
  metadata(principal, sourceVersionId, value) {
    const id = randomUUID(); this.db.prepare('INSERT INTO analytics_metadata VALUES (?,?,?,?,?,?)').run(id, principal.tenantId, sourceVersionId, principal.userId, JSON.stringify(value), Date.now()); return id
  }
  saveDataset(principal, revision, input) {
    return this.mutation(principal, revision, 'analytics.dataset.save', () => {
      const old = input.id && this.require('dataset', principal.tenantId, input.id)
      if (old && (old.ownerId !== principal.userId || old.solutionVersionId !== input.solutionVersionId)) fail('DATASET_FORBIDDEN', '只能为自己的同方案数据集保存新版本。', 403)
      if (old && old.latestVersionId !== input.baseVersionId) fail('VERSION_CONFLICT', '数据集已更新。', 409)
      const id = old?.id ?? randomUUID(), versionId = randomUUID(), now = Date.now()
      if (!old) this.db.prepare('INSERT INTO analytics_datasets VALUES (?,?,?,?,?,?,?)').run(id, principal.tenantId, principal.userId, input.solutionVersionId, input.name, null, now)
      const version = this.db.prepare('SELECT COALESCE(MAX(version),0)+1 AS n FROM analytics_dataset_versions WHERE tenant_id=? AND dataset_id=?').get(principal.tenantId, id).n
      this.db.prepare('INSERT INTO analytics_dataset_versions VALUES (?,?,?,?,?,?,?)').run(versionId, principal.tenantId, id, input.sourceVersionId, version, JSON.stringify(input.definition), now)
      this.db.prepare('UPDATE analytics_datasets SET latest_version_id=?,name=? WHERE tenant_id=? AND id=?').run(versionId, input.name, principal.tenantId, id)
      return this.require('datasetVersion', principal.tenantId, versionId)
    })
  }
  acl(tenantId, id) { return this.db.prepare('SELECT subject_type AS subjectType,subject_id AS subjectId,actions FROM analytics_acl WHERE tenant_id=? AND artifact_id=?').all(tenantId, id).map(r => ({ ...r, actions: JSON.parse(r.actions) })) }
  canArtifact(principal, artifact, action, roleIds = []) {
    return artifact.ownerId === principal.userId || this.acl(principal.tenantId, artifact.id).some(g => (g.subjectType === 'user' ? g.subjectId === principal.userId : roleIds.includes(g.subjectId)) && g.actions.includes(action))
  }
  artifactVersion(principal, artifactId, solutionVersionId, spec, metadata = {}) {
    const now = Date.now(), versionId = randomUUID()
    const version = this.db.prepare('SELECT COALESCE(MAX(version),0)+1 AS n FROM analytics_artifact_versions WHERE tenant_id=? AND artifact_id=?').get(principal.tenantId, artifactId).n
    this.db.prepare('INSERT INTO analytics_artifact_versions VALUES (?,?,?,?,?,?,?,?)').run(versionId, principal.tenantId, artifactId, solutionVersionId, version, JSON.stringify({ spec, ...metadata }), principal.userId, now)
    for (const binding of spec.datasets) this.db.prepare('INSERT INTO analytics_artifact_bindings VALUES (?,?,?,?)').run(principal.tenantId, versionId, binding.id, binding.datasetVersionId)
    this.db.prepare('UPDATE analytics_artifacts SET title=?,draft_version_id=?,revision=revision+1,updated_at=? WHERE tenant_id=? AND id=?').run(spec.title, versionId, now, principal.tenantId, artifactId)
    return { artifact: this.require('artifact', principal.tenantId, artifactId), version: this.require('artifactVersion', principal.tenantId, versionId) }
  }
  saveArtifact(principal, revision, input) {
    return this.mutation(principal, revision, 'analytics.artifact.save', () => {
      const old = input.id && this.require('artifact', principal.tenantId, input.id)
      if (old && (old.draftVersionId !== input.baseVersionId || old.lifecycle !== 'active')) fail('VERSION_CONFLICT', '草稿已变更或产物已归档。', 409)
      const id = old?.id ?? randomUUID(), now = Date.now()
      if (!old) this.db.prepare('INSERT INTO analytics_artifacts(id,tenant_id,owner_id,title,created_at,updated_at) VALUES (?,?,?,?,?,?)').run(id, principal.tenantId, principal.userId, input.spec.title, now, now)
      return { id, ...this.artifactVersion(principal, id, input.solutionVersionId, input.spec, input.metadata) }
    }, input.idempotency)
  }
  validateArtifact(principal, versionId, fingerprint, checks) {
    const id = randomUUID(); this.db.prepare('INSERT INTO analytics_validations VALUES (?,?,?,?,?,?,?)').run(id, principal.tenantId, versionId, fingerprint, JSON.stringify(checks), principal.userId, Date.now()); return { id, fingerprint, checks }
  }
  release(principal, revision, input) {
    return this.mutation(principal, revision, `analytics.artifact.${input.operation}`, () => {
      const artifact = this.require('artifact', principal.tenantId, input.id)
      if (artifact.lifecycle !== 'active' || artifact.revision !== input.expectedRevision) fail('VERSION_CONFLICT', '产物已更新。', 409)
      const v = input.versionId ? this.require('artifactVersion', principal.tenantId, input.versionId) : null
      if (v && v.artifactId !== artifact.id) fail('NOT_FOUND', '版本不属于此产物。', 404)
      this.db.prepare('INSERT INTO analytics_releases VALUES (?,?,?,?,?,?,?,?)').run(randomUUID(), principal.tenantId, artifact.id, v?.id ?? null, artifact.publishedVersionId, input.operation, principal.userId, Date.now())
      this.db.prepare('UPDATE analytics_artifacts SET published_version_id=?,revision=revision+1,updated_at=? WHERE tenant_id=? AND id=?').run(v?.id ?? null, Date.now(), principal.tenantId, artifact.id)
      return this.require('artifact', principal.tenantId, artifact.id)
    }, input.idempotency)
  }
  setAcl(principal, revision, id, expectedRevision, grants) {
    return this.mutation(principal, revision, 'analytics.artifact.share', () => {
      const artifact = this.require('artifact', principal.tenantId, id)
      if (artifact.revision !== expectedRevision) fail('VERSION_CONFLICT', '产物权限已更新。', 409)
      for (const g of grants) {
        if (g.subjectType === 'role') this.store.roleIn(principal.tenantId, g.subjectId)
        else if (!this.db.prepare('SELECT 1 FROM memberships WHERE tenant_id=? AND user_id=? AND disabled=0').get(principal.tenantId, g.subjectId)) fail('ACL_SCOPE', '接收者不是当前租户的有效成员。')
      }
      this.db.prepare('DELETE FROM analytics_acl WHERE tenant_id=? AND artifact_id=?').run(principal.tenantId, id)
      for (const g of grants) this.db.prepare('INSERT INTO analytics_acl VALUES (?,?,?,?,?)').run(principal.tenantId, id, g.subjectType, g.subjectId, JSON.stringify(g.actions))
      this.db.prepare('UPDATE analytics_artifacts SET revision=revision+1 WHERE tenant_id=? AND id=?').run(principal.tenantId, id)
      this.store.bump(principal.tenantId); return this.require('artifact', principal.tenantId, id)
    })
  }
  lifecycle(principal, revision, id, expectedRevision, state) {
    return this.mutation(principal, revision, 'analytics.artifact.' + state, () => {
      const artifact = this.require('artifact', principal.tenantId, id)
      if (artifact.revision !== expectedRevision) fail('VERSION_CONFLICT', '产物已更新。', 409)
      this.db.prepare('UPDATE analytics_artifacts SET lifecycle=?,published_version_id=NULL,revision=revision+1 WHERE tenant_id=? AND id=?').run(state, principal.tenantId, id)
      this.store.bump(principal.tenantId); return { id, lifecycle: state }
    })
  }
  versions(tenantId, artifactId) { return this.db.prepare('SELECT * FROM analytics_artifact_versions WHERE tenant_id=? AND artifact_id=? ORDER BY version DESC LIMIT 100').all(tenantId, artifactId).map(unpack) }
  saveRun(principal, revision, input) {
    return this.mutation(principal, revision, 'analytics.analysis.checkpoint', () => {
      const old = input.id && this.require('run', principal.tenantId, input.id)
      if (old && (old.ownerId !== principal.userId || old.solutionVersionId !== input.solutionVersionId || old.sessionId !== input.sessionId)) fail('RUN_FORBIDDEN', '分析任务不属于当前会话。', 403)
      if (old && old.revision !== input.expectedRevision) fail('VERSION_CONFLICT', '分析状态已更新。', 409)
      const id = old?.id ?? randomUUID(), now = Date.now()
      if (!old) this.db.prepare('INSERT INTO analytics_runs(id,tenant_id,owner_id,solution_version_id,session_id,status,stage,data,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)').run(id, principal.tenantId, principal.userId, input.solutionVersionId, input.sessionId ?? null, input.status, input.stage, JSON.stringify(input.checkpoint), now, now)
      else this.db.prepare('UPDATE analytics_runs SET status=?,stage=?,data=?,revision=revision+1,updated_at=? WHERE tenant_id=? AND id=?').run(input.status, input.stage, JSON.stringify(input.checkpoint), now, principal.tenantId, id)
      this.db.prepare('INSERT INTO analytics_events(tenant_id,run_id,kind,data,created_at) VALUES (?,?,?,?,?)').run(principal.tenantId, id, input.stage, JSON.stringify({ status: input.status }), now)
      return this.require('run', principal.tenantId, id)
    })
  }
  events(tenantId, id, after = 0) { return this.db.prepare('SELECT * FROM analytics_events WHERE tenant_id=? AND run_id=? AND id>? ORDER BY id LIMIT 100').all(tenantId, id, after).map(unpack) }
  sessionRun(principal, sessionId, solutionVersionId) { return unpack(this.db.prepare('SELECT * FROM analytics_runs WHERE tenant_id=? AND owner_id=? AND session_id=? AND solution_version_id=? ORDER BY created_at DESC,rowid DESC LIMIT 1').get(principal.tenantId, principal.userId, sessionId, solutionVersionId)) }
  queryRun(principal, value) {
    const id = value.executionId ?? randomUUID(); this.db.prepare('INSERT OR REPLACE INTO analytics_query_runs VALUES (?,?,?,?,?)').run(id, principal.tenantId, principal.userId, JSON.stringify(value), Date.now()); return id
  }
  budget(principal, runId, sessionId, operation, limit) {
    const key = runId ?? sessionId
    if (!key) fail('RUN_REQUIRED', '查询需要分析任务或会话。')
    const since = Date.now() - 30 * 60 * 1000
    const count = this.db.prepare('SELECT COUNT(*) AS n FROM analytics_query_runs WHERE tenant_id=? AND actor_id=? AND created_at>? AND json_extract(data,\'$.budgetKey\')=? AND json_extract(data,\'$.budgetOperation\')=?').get(principal.tenantId, principal.userId, since, key, operation).n
    const overall = this.db.prepare("SELECT COUNT(*) AS n FROM analytics_query_runs WHERE tenant_id=? AND actor_id=? AND created_at>? AND json_extract(data,'$.operation')<>'dataset:execute-bound'").get(principal.tenantId, principal.userId, since).n
    if (overall >= 100) fail('BUDGET_EXCEEDED', '当前用户最近30分钟的100次分析额度已用完。请保存进度并停止重试，等待额度释放后继续；新消息不会重置额度。', 429)
    if (count >= limit) {
      const phase = { explore: '元数据探索', query: '查询预览', save: '数据集保存校验' }[operation] ?? operation
      fail('BUDGET_EXCEEDED', `当前分析任务最近30分钟的${phase}额度（${limit}次）已用完。请停止重试；新消息不会重置额度。探索和预览已完成时可复用已核实字段直接保存数据集，保存校验有独立额度。`, 429)
    }
  }
  dependencies(tenantId, sourceVersionId) {
    return this.db.prepare('SELECT DISTINCT a.id,a.title FROM analytics_artifacts a JOIN analytics_artifact_versions v ON v.tenant_id=a.tenant_id AND v.artifact_id=a.id JOIN analytics_artifact_bindings b ON b.tenant_id=v.tenant_id AND b.artifact_version_id=v.id JOIN analytics_dataset_versions d ON d.tenant_id=b.tenant_id AND d.id=b.dataset_version_id WHERE a.tenant_id=? AND d.source_version_id=? AND a.lifecycle<>\'deleted\' LIMIT 100').all(tenantId, sourceVersionId)
  }
}
