/** Global login identity and tenant-scoped authority are independent. */
export type UserRole = 'user' | 'superadmin';
export interface Principal { userId: string; tenantId: string; username: string; role: UserRole; roleIds?: string[]; tenantAdmin?: boolean; integration?: ExternalPrincipal }
export interface User { id: string; username: string; passwordHash: string; localLoginEnabled?: boolean; disabled: boolean; createdAt: number; role?: UserRole }
export interface AccountSummary { userId: string; username: string; role: UserRole; disabled: boolean; createdAt: number; tenantId: string; organization: string }
export interface Session { tokenHash: string; userId: string; tenantId: string; expiresAt: number; createdAt: number }
export interface AccountSeed { user: User; tenant: { id: string; name: string; createdAt: number } }
export interface AccountUpdate { user: AccountSummary; revokedTokenHashes: string[] }
export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
export interface Resource { id: string; kind: 'preset' | 'mcp' | 'tool'; name: string; description: string; config: Record<string, Json>; disabled: boolean; revision: number; tenantId?: string | null; hasHeaders?: boolean; headerNames?: string[] }
export interface AnalyticsManifest { version: 2; executionMode: 'data-gateway'; dataSources: Array<{ sourceId: string; sourceVersionId: string }>; capabilities: string[]; components: Array<{ type: string; version: string }>; queryLimits: { timeoutMs: number; maxRows: number; maxBytes: number } }
export interface SolutionManifest { analytics?: AnalyticsManifest; preset: string; tools: string[]; mcps: string[]; instructions: string; snapshots: Record<string, { revision: number; config: Record<string, Json> }> }
export interface SolutionVersion { id: string; solutionId: string; tenantId: string | null; name: string; version: number; manifest: SolutionManifest; disabled: boolean; createdAt: number }
export interface AccessSnapshot { platform: boolean; tenantId: string; userId: string; revision: number; legacyOwner: string | null; legacyRuntime: boolean; preferredSolution?: string | null; tenantAdmin: boolean; roleIds: string[]; resources: Resource[]; solutions: Array<SolutionVersion & { available: boolean; missing: string[]; capabilities?: string[] }>; bindings: Array<{ resourceId: string; config: Record<string, Json>; credential: string | null }> }
export interface RbacCommands {
  'mcp.save': { tenantId?: string; scope?: 'tenant' | 'platform'; id?: string; name: string; description?: string; serverName: string; url: string; transport: 'sse' | 'streamable-http'; userIdentity?: boolean; headersSecret?: string | null; discoveredTools: Array<{ name: string; toolName: string; description?: string }> };
  'mcp.status': { tenantId?: string; scope?: 'tenant' | 'platform'; id: string; disabled: boolean };
  'tenant.create': { name: string };
  'tenant.status': { tenantId: string; disabled: boolean };
  'resource.put': { id: string; kind: Resource['kind']; name: string; description?: string; config: Resource['config'] };
  'resource.describe': { id: string; description: string };
  'resource.status': { id: string; disabled: boolean };
  'tenant.grants': { tenantId: string; resources: string[] };
  'tenant.solutions': { tenantId: string; solutions: string[]; includeDependencies?: boolean; copyTenantSolutions?: boolean };
  'member.create': { tenantId: string; username: string; passwordHash: string; roles?: string[] };
  'member.add': { tenantId: string; sourceTenantId: string; username: string; roles?: string[] };
  'member.update': { tenantId: string; userId: string; roles?: string[]; disabled?: boolean };
  'role.create': { tenantId: string; name: string };
  'role.permissions': { tenantId: string; roleId: string; solutions: string[] };
  'role.analytics': { tenantId?: string; roleId: string; solutionVersionId: string; actions: string[]; grantSolution?: boolean };
  'solution.publish': { analytics?: AnalyticsManifest; tenantId?: string; scope?: 'platform' | 'tenant'; solutionId?: string; name: string; preset: string; tools?: string[]; mcps?: string[]; instructions?: string; presetConfig?: Resource['config'] };
  'solution.status': { tenantId?: string; id: string; disabled: boolean };
  'binding.put': { tenantId: string; resourceId: string; credential?: string | null; headersSecret?: string | null };
}
/** Providers own SQL, monotonic migrations, tenant constraints and atomic audit writes. */
export interface GoociStore {
  readonly version: 8;
  readonly integrations: IntegrationRepository;
  bootstrapAdmin(seed: AccountSeed): Promise<boolean>;
  getSuperAdmin(): Promise<User | undefined>;
  createAccount(seed: AccountSeed): Promise<void>;
  listUsers(offset?: number, limit?: number): Promise<{ items: AccountSummary[]; total: number }>;
  updateUser(userId: string, changes: { disabled?: boolean; passwordHash?: string }): Promise<AccountUpdate | undefined>;
  changePassword(userId: string, oldHash: string, newHash: string): Promise<AccountUpdate | undefined>;
  getUser(userId: string): Promise<User | undefined>;
  /** Without a tenant, only the platform administrator can be resolved. */
  findUser(username: string, tenantId?: string): Promise<User | undefined>;
  listLoginTenants(): Promise<Array<{ tenantId: string; name: string }>>;
  getPrincipal(userId: string, tenantId?: string): Promise<Principal | undefined>;
  putSession(session: Session): Promise<void>;
  getSession(tokenHash: string, now: number): Promise<(Session & { principal: Principal }) | undefined>;
  deleteSession(tokenHash: string): Promise<void>;
  deleteExpiredSessions(now: number): Promise<void>;
  consumeLoginAttempt(key: string, now: number, windowMs: number, limit: number): Promise<boolean>;
  clearLoginAttempts(key: string): Promise<void>;
  listTenants(userId: string): Promise<Array<{ tenantId: string; name: string; disabled: boolean }>>;
  mcpAccess(principal: Principal, options?: { tenantId?: string; scope?: 'platform' | 'tenant'; id?: string }): Promise<{ config: Resource['config']; headers?: string | null } | undefined>;
  rbacRead(principal: Principal, kind: 'platform' | 'tenant' | 'solutions' | 'audit', options?: { tenantId?: string }): Promise<unknown>;
  rbacWrite<K extends keyof RbacCommands>(principal: Principal, command: K, input: RbacCommands[K]): Promise<{ tenantId: string; id?: string; userId?: string; solutionId?: string; version?: number; grantedResources?: string[]; copiedSolutions?: Array<{ sourceId: string; id: string }> }>;
  accessSnapshot(principal: Principal): Promise<AccessSnapshot>;
  setPreferredSolution(principal: Principal, versionId: string): Promise<void>;
  bindNativeSession(principal: Principal, sessionId: string, versionId: string, replace?: boolean): Promise<{ versionId: string }>;
  nativeSessionBinding(principal: Principal, sessionId: string): Promise<{ versionId: string } | undefined>;
  appendAudit(entry: { tenantId?: string | null; actorId?: string | null; action: string; target?: string | null; details?: Record<string, Json | undefined> }): Promise<void>;
  close(): Promise<void>;
}
export class StoreConflict extends Error {}
export class StoreProtected extends Error {}
export class StoreAccessError extends Error { code: string; status: number; constructor(code: string, message: string, status?: number) }
export function requireStore(store: GoociStore): GoociStore;

export interface ExternalPrincipal { clientId: string; subject: string; externalTenant: string; identitySource: string }
export interface IntegrationClient { clientId: string; tenantId: string; name: string; identitySource: string; externalTenant: string; origins: string[]; defaultRoles: string[]; solutions: string[]; autoProvision: boolean; disabled: boolean; revision: number }
export interface IntegrationRepository {
  list(principal: Principal, tenantId: string): Promise<IntegrationClient[]>;
  get(clientId: string): Promise<IntegrationClient | undefined>;
  credential(clientId: string): Promise<string | undefined>;
  secret(principal: Principal, clientId: string): Promise<string>;
  save(principal: Principal, input: Omit<IntegrationClient, 'revision'> & { create?: boolean }, secret?: { hash: string; encrypted: string }): Promise<IntegrationClient>;
  ticket(hash: string, client: IntegrationClient, payload: Record<string, Json>, expiresAt: number): Promise<void>;
  exchange(hash: string, challenge: string, nonce: string, session: Pick<Session, 'tokenHash' | 'createdAt' | 'expiresAt'>): Promise<{ created: boolean; userId: string }>;
  session(hash: string): ExternalPrincipal | null | undefined;
  active(principal: Principal): IntegrationClient;
  revoke(clientId: string, selector: { subject?: string; externalSession?: string }): Promise<void>;
  status(clientId: string, subject: string, disabled: boolean): Promise<void>;
}
