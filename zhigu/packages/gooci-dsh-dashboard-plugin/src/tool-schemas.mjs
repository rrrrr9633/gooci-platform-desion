import { COMPONENTS } from '@gooci/dsh-analytics-core'
const string = { type: 'string', minLength: 1 }
const object = (properties, required = [], additionalProperties = false) => ({ type: 'object', properties, required, additionalProperties })
const map = { type: 'object', additionalProperties: true }
const enumeration = values => ({ type: 'string', enum: values })
const array = items => ({ type: 'array', items })
const queryDefinition = object({ kind: { const: 'sql', type: 'string' }, dialect: enumeration(['mysql', 'postgresql', 'sqlite']), sql: string, parameterSchema: { type: 'object', additionalProperties: object({ type: enumeration(['string', 'number', 'integer', 'boolean', 'date', 'datetime']), required: { type: 'boolean' }, default: {}, enum: array({}), minimum: { type: 'number' }, maximum: { type: 'number' }, maxLength: { type: 'integer' } }, ['type']) } }, ['kind', 'sql'])
const spec = object({
  schemaVersion: { type: 'integer', const: 1 }, type: { type: 'string', const: 'dashboard' }, title: string,
  layout: object({ display: enumeration(['responsive', 'fixed']), mode: { const: 'grid' }, columns: { const: 24 } }), theme: object({ preset: enumeration(['dark', 'light']) }),
  presentation: object({ mode: enumeration(['industrial', 'code']), width: { type: 'integer', minimum: 320, maximum: 3840 }, height: { type: 'integer', minimum: 320, maximum: 3840 }, subtitle: { type: 'string' }, footnote: { type: 'string' }, html: { type: 'string' }, css: { type: 'string' }, js: { type: 'string' } }, ['mode']),
  datasets: { ...array(object({ id: string, datasetVersionId: { ...string, description: '必须引用 dataset_save_version 返回的真实 id。' }, parameterBindings: { type: 'object', additionalProperties: object({ filterId: string }, ['filterId']) } }, ['id', 'datasetVersionId'])), minItems: 1, maxItems: 16 },
  widgets: { ...array(object({ id: string, title: string, component: object({ type: enumeration(COMPONENTS), version: { type: 'string', const: '1' } }, ['type', 'version']), datasetId: string, text: string, appearance: object({ variant: enumeration(['default', 'gauge', 'progress', 'status', 'factory', 'safety', 'quality']), unit: { type: 'string' }, precision: { type: 'integer', minimum: 0, maximum: 4 }, icon: string, accent: string, subtitle: { type: 'string' }, max: { type: 'number' }, targetField: string, progressField: string, trendField: string, columns: array(object({ field: string, label: string, format: enumeration(['text', 'number', 'progress', 'status']) }, ['field', 'label'])) }), encoding: object({ x: string, y: string, value: string }), layout: object({ x: { type: 'integer', minimum: 0 }, y: { type: 'integer', minimum: 0 }, w: { type: 'integer', minimum: 1, maximum: 24 }, h: { type: 'integer', minimum: 1 } }, ['x', 'y', 'w', 'h']) }, ['id', 'component', 'layout'])), minItems: 0, maxItems: 32 },
  filters: array(object({ id: string, label: string, type: enumeration(['text', 'select', 'date', 'number']), default: {}, options: array({}) }, ['id', 'type'])),
  interactions: array(object({ widgetId: string, action: { type: 'string', const: 'setFilter' }, field: string, filterId: string }, ['widgetId', 'action', 'field', 'filterId'])),
  refresh: object({ intervalSeconds: { type: 'integer', minimum: 10, maximum: 3600 }, pauseWhenHidden: { type: 'boolean' } }),
}, ['schemaVersion', 'type', 'title', 'datasets', 'widgets'])
const source = { sourceVersionId: { ...string, description: 'data_source_list 返回的 sourceVersionId，不能使用租户 ID 或 MCP ID。' }, runId: string }
const query = { ...source, queryDefinition, previewParameters: map }
const artifact = { artifactId: string, versionId: string, runId: string }
export const TOOL_SCHEMAS = {
  data_source_list: object({}),
  data_catalog_search: object({ ...source, search: string }, ['sourceVersionId']),
  data_entity_describe: object({ ...source, entity: string }, ['sourceVersionId', 'entity']),
  data_entity_profile: object({ ...query, entity: string }, ['sourceVersionId', 'entity']),
  data_query_preview: object(query, ['sourceVersionId', 'queryDefinition']),
  dataset_save_version: object({ ...query, name: string, id: string, baseVersionId: string, semantics: object({ description: string, timezone: string, grain: string, assumptions: array(string), confirmed: { type: 'boolean' } }, ['description', 'confirmed']) }, ['name', 'sourceVersionId', 'queryDefinition', 'semantics']),
  analysis_checkpoint: object({ id: string, expectedRevision: { type: 'integer', minimum: 1 }, status: enumeration(['pending', 'running', 'waiting_input', 'succeeded', 'failed', 'cancelled', 'interrupted']), stage: enumeration(['understand', 'discover', 'clarify', 'plan', 'query', 'compose', 'validate', 'ready']), checkpoint: map }, ['status', 'stage', 'checkpoint']),
  artifact_create_draft: object({ spec, idempotencyKey: string, runId: string }, ['spec']),
  artifact_read: object({ ...artifact, search: { ...string, maxLength: 120 } }),
  artifact_patch_draft: object({ artifactId: string, baseVersionId: string, changes: array(object({ op: enumeration(['add', 'replace', 'remove']), path: string, value: {} }, ['op', 'path'])), runId: string }, ['artifactId', 'baseVersionId', 'changes']),
  artifact_validate: object(artifact, ['artifactId', 'versionId']),
  artifact_publish: object({ ...artifact, expectedRevision: { type: 'integer', minimum: 1 }, idempotencyKey: string }, ['artifactId', 'versionId', 'expectedRevision']),
}

// DSH's author schema uses required:true on each property and boolean openness.
// Keep JSON Schema for server validation, project only supported annotations here.
export function dshSchema(schema) {
  const type = schema.type ?? (schema.const === undefined ? 'json' : typeof schema.const)
  const out = { type, ...(schema.description ? { description: schema.description } : {}) }
  if (schema.const !== undefined) out.const = schema.const
  if (schema.enum) out.enum = schema.enum
  if (type === 'object') {
    out.additionalProperties = schema.additionalProperties !== false
    if (schema.properties) out.properties = Object.fromEntries(Object.entries(schema.properties).map(([key, value]) => [key, { ...dshSchema(value), ...(schema.required?.includes(key) ? { required: true } : {}) }]))
  }
  if (type === 'array') out.items = dshSchema(schema.items ?? {})
  return out
}
