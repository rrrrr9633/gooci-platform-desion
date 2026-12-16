import type { AccessSnapshot, Json } from '@gooci/dsh-storage';
export type DataSourceKind = 'mcp' | 'database' | 'file';
export type Dialect = 'mysql' | 'postgresql' | 'sqlite';
export type ComponentType = 'metric' | 'line' | 'area' | 'bar' | 'pie' | 'ranking' | 'table' | 'text';
export type AnalysisCapability = 'source:explore' | 'dataset:author' | 'dataset:execute-bound' | `artifact:${'create' | 'view' | 'edit' | 'publish' | 'share' | 'copy' | 'archive' | 'delete'}`;
export interface QueryLimits { timeoutMs: number; maxRows: number; maxBytes: number }
export interface ParameterDefinition { type: 'string' | 'number' | 'integer' | 'boolean' | 'date' | 'datetime'; required?: boolean; default?: string | number | boolean | null; enum?: Array<string | number | boolean>; minimum?: number; maximum?: number; maxLength?: number }
export interface QueryDefinition { kind: 'sql'; dialect?: Dialect; sql: string; parameterSchema?: Record<string, ParameterDefinition> }
export interface ResultColumn { name: string; type: 'string' | 'integer' | 'decimal' | 'boolean' | 'date' | 'datetime' | 'json'; nullable: boolean; typeConfidence?: 'declared' | 'inferred' | 'unknown' }
export interface TableResult { columns: ResultColumn[]; rows: Json[][]; meta: { fetchedAt: string; rowCount: number; truncated: boolean; warnings: string[]; executionId?: string; pageSize?: number; schemaVerified?: boolean } }
export interface McpOperation { toolResourceId: string; args: Record<string, Json>; sqlArgument?: string; entityArgument?: string; resultPath?: string; columnsPath?: string }
export interface McpSourceConfig { kind: 'mcp'; profile?: 'generic' | 'lowcode'; readOnlyMode?: 'upstream' | 'gateway'; validation?: { checkedAt: number; checks: string[]; warnings: string[]; upstreamTenant?: string; upstreamReadOnly?: boolean }; mcpResourceId: string; dialect: Dialect; readOnly: true; dataScope: 'tenant'; operations: { executeQuery: McpOperation; listEntities?: McpOperation; describeEntity?: McpOperation; authContext?: McpOperation }; catalogScope: string[]; tableAllowlist: string[]; queryLimits: QueryLimits }
export interface McpToolContract { name: string; inputSchema: Record<string, Json>; outputSchema?: Record<string, Json> }
export interface SourceVersion<C = McpSourceConfig> { id: string; tenantId: string; sourceId: string; version: number; config: C; toolContracts: Record<string, McpToolContract>; createdAt: number }
/** Host-only connector. Identity is supplied by current authorization, never by model arguments. */
export interface DataSourceAdapter<C = McpSourceConfig> {
  readonly kind: DataSourceKind;
  readonly protocolVersion: 1;
  capabilities(config: C): { query: boolean; listEntities: boolean; describeEntity: boolean; cancellation: 'transport' | 'statement' };
  discover(snapshot: AccessSnapshot, config: C, signal?: AbortSignal): Promise<Record<string, McpToolContract>>;
  query(snapshot: AccessSnapshot, source: SourceVersion<C>, compiled: { sql: string }, options: { signal?: AbortSignal; limits: QueryLimits }): Promise<TableResult>;
  metadata(snapshot: AccessSnapshot, source: SourceVersion<C>, operation: 'listEntities' | 'describeEntity', request: { entity?: string }, options: { signal?: AbortSignal; limits: QueryLimits }): Promise<TableResult>;
}
export interface DashboardSpec {
  schemaVersion: 1; type: 'dashboard'; title: string;
  layout?: { mode?: 'grid'; columns?: 24; display?: 'responsive' | 'fixed' };
  theme?: { preset: 'dark' | 'light' };
  presentation?: { mode: 'industrial' | 'code'; width?: number; height?: number; subtitle?: string; footnote?: string; html?: string; css?: string; js?: string };
  filters?: Array<{ id: string; label: string; type: 'text' | 'select' | 'date' | 'number'; default?: string | number; options?: Array<string | number | { label: string; value: string | number }> }>;
  datasets: Array<{ id: string; datasetVersionId: string; parameterBindings?: Record<string, { filterId: string }> }>;
  widgets: Array<{ id: string; title: string; component: { type: ComponentType; version: '1' }; datasetId?: string; encoding?: { x?: string; y?: string; value?: string }; text?: string; appearance?: { variant?: 'default' | 'gauge' | 'progress' | 'status' | 'factory' | 'safety' | 'quality'; unit?: string; precision?: number; icon?: string; accent?: string; subtitle?: string; max?: number; targetField?: string; progressField?: string; trendField?: string; columns?: Array<{ field: string; label: string; format?: 'text' | 'number' | 'progress' | 'status' }> }; layout: { x: number; y: number; w: number; h: number } }>;
  interactions?: Array<{ widgetId: string; action: 'setFilter'; field: string; filterId: string }>;
  refresh?: { intervalSeconds: number; pauseWhenHidden?: boolean };
}
export const CAPABILITIES: readonly AnalysisCapability[];
export const COMPONENTS: readonly ComponentType[];
export const TOOL_NAMES: readonly string[];
export const TOOL_ACTIONS: Readonly<Record<string, AnalysisCapability>>;
export const LIMITS: Readonly<QueryLimits & { refreshSeconds: number }>;
export const ANALYTICS_INSTRUCTIONS: string;
export function fail(code: string, message: string, status?: number): never;
export function text(value: unknown, label?: string, max?: number): string;
export function data<T>(value: T, maxBytes?: number): T;
export function digest(value: unknown): string;
export function unique(values: unknown, label?: string, max?: number): string[];
export function policy(input?: Partial<QueryLimits>): QueryLimits;
export function sourceConfig(input: unknown): McpSourceConfig;
export function parameters(schema?: Record<string, ParameterDefinition>, values?: Record<string, unknown>): Record<string, string | number | boolean | null>;
export type NormalizedDashboardSpec = Required<Omit<DashboardSpec, 'presentation'>> & Pick<DashboardSpec, 'presentation'>;
export function validateSpec(input: unknown): NormalizedDashboardSpec;
export function patchSpec(spec: DashboardSpec, changes: Array<{ op: 'add' | 'replace' | 'remove'; path: string; value?: Json }>): Required<DashboardSpec>;
export function analyticsManifest(input: unknown): import('@gooci/dsh-storage').AnalyticsManifest | undefined;
export function dependencies(manifest: import('@gooci/dsh-storage').SolutionManifest): string[];
