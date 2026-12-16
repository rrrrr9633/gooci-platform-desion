const CLOUD_REDEEM_URL = 'https://goocidata.top/api/cloud-launch/redeem'
const CODE = /^[A-Za-z0-9_-]{43}$/
const DEPLOYMENT_ID = /^[A-Fa-f0-9-]{36}$/
const MODULE = /^[A-Z][A-Z0-9_]{0,49}$/

export interface CloudLaunchIdentity {
  readonly deploymentId: string
  readonly userId: string
  readonly appCode: string
  readonly modules: readonly string[]
}

function record(value: unknown): Record<string, unknown> | undefined {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown> : undefined
}

function deploymentConfig(deploymentId: string, credential: string) {
  if (!DEPLOYMENT_ID.test(deploymentId) || !/^[\x21-\x7e]{1,256}$/.test(credential)) {
    throw new Error('Invalid Gooci deployment configuration')
  }
}

function modulesOf(value: unknown): string[] | undefined {
  if (!Array.isArray(value) || !value.every((module): module is string => typeof module === 'string' && MODULE.test(module))) {
    return undefined
  }
  return [...new Set(value)]
}

/** Only fixed messages and the upstream HTTP status may reach the review page. */
export class ImplantError extends Error {
  readonly status: 400 | 502 | 504

  constructor(status: 400 | 502 | 504, message: string) {
    super(message)
    this.status = status
  }
}

class LaunchBusinessError extends Error {}

class LaunchHttpError extends Error {
  readonly status: number

  constructor(status: number) {
    super()
    this.status = status
  }
}

const cleanupFailures = {
  AUTHENTICATION: [403, '工作台未通过中台部署认证，请核对服务间认证配置'],
  EMPLOYEE: [403, '工作台未确认当前员工与本企业的关联'],
  ACCESS: [403, '工作台拒绝当前企业或员工访问中台'],
  ROLE: [403, '当前员工未通过工作台企业管理员角色核验'],
  OWNERSHIP: [403, '工作台缺少匹配的本企业项目发布记录，请联系作者或审核人'],
  INVALID_REQUEST: [403, '工作台未接受项目核验参数，请核对两端版本'],
  UNVERIFIED: [403, '未取得可信的工作台核验结果，操作已拒绝'],
  UNAVAILABLE: [503, '工作台权限核验服务不可用，请稍后重试'],
} as const

/** Only a scoped workbench refusal can name a failed business check. Never forward response text. */
export class CleanupFailure extends Error {
  readonly status: number

  constructor(readonly reason: keyof typeof cleanupFailures) {
    super(cleanupFailures[reason][1])
    this.status = cleanupFailures[reason][0]
  }
}

async function cleanupRejection(response: Response): Promise<CleanupFailure> {
  if (response.status !== 403 && response.status !== 400) {
    await response.body?.cancel().catch(() => undefined)
    return new CleanupFailure('UNAVAILABLE')
  }
  const body = record(await response.json().catch(() => undefined))
  if (body?.scope === 'plant-cleanup') {
    if (response.status === 400 && body.reason === 'INVALID_REQUEST') return new CleanupFailure('INVALID_REQUEST')
    if (response.status === 403) {
      switch (body.reason) {
        case 'AUTHENTICATION': case 'EMPLOYEE': case 'ACCESS': case 'ROLE': case 'OWNERSHIP':
          return new CleanupFailure(body.reason)
      }
    }
  }
  return new CleanupFailure('UNVERIFIED')
}

async function postLaunch(request: typeof fetch, url: string, credential: string, body: Record<string, string>,
  scope?: 'plant-cleanup') {
  const response = await request(url, {
    method: 'POST',
    redirect: 'error',
    signal: AbortSignal.timeout(5000),
    headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential },
    body: JSON.stringify(body),
  })
  if (!response.ok) {
    if (scope === 'plant-cleanup') throw await cleanupRejection(response)
    await response.body?.cancel().catch(() => undefined)
    throw new LaunchHttpError(response.status)
  }
  const envelope = record(await response.json())
  if (typeof envelope?.code === 'number' && envelope.code !== 0) {
    if (scope === 'plant-cleanup') throw new CleanupFailure('UNVERIFIED')
    throw new LaunchBusinessError()
  }
  const data = record(envelope?.data)
  if (envelope?.code !== 0 || !data) throw new SyntaxError()
  return data
}

/** Exchange a launch code on the server. The returned grants are a snapshot, not a session or a continuing authorization decision. */
export function createCloudLaunchRedeemer(deploymentId: string, credential: string, request: typeof fetch = fetch,
  redeemUrl = CLOUD_REDEEM_URL) {
  deploymentConfig(deploymentId, credential)
  return async (code: string): Promise<CloudLaunchIdentity> => {
    if (!CODE.test(code)) throw new Error('Invalid Gooci launch code')
    try {
      const data = await postLaunch(request, redeemUrl, credential, { deploymentId, code })
      const { userId, appCode } = data
      const modules = modulesOf(data.modules)
      if (typeof userId !== 'string' || !userId.trim() || userId.length > 128
        || typeof appCode !== 'string' || !MODULE.test(appCode) || !modules || !modules.includes(appCode)) throw new Error()
      return { deploymentId, userId, appCode, modules }
    } catch {
      throw new Error('Gooci launch redemption failed')
    }
  }
}

/** Write one reviewed pack into the console catalog. Not a review decision. */
export function createCloudLaunchImplant(deploymentId: string, credential: string, request: typeof fetch = fetch,
  implantUrl = 'https://goocidata.top/api/cloud-launch/implant') {
  deploymentConfig(deploymentId, credential)
  return async (input: { userId: string; appCode: string; appName: string; targetUrl: string }) => {
    if (!input.userId.trim() || input.userId.length > 128 || !MODULE.test(input.appCode)
      || !input.appName.trim() || input.appName.length > 80 || !input.targetUrl.trim()) {
      throw new ImplantError(400, '发布参数无效，请核对用户、应用编码、名称和入口地址')
    }
    try {
      const data = await postLaunch(request, implantUrl, credential, {
        deploymentId,
        userId: input.userId,
        ...('projectId' in input && typeof input.projectId === 'string' ? { projectId: input.projectId } : {}),
        appCode: input.appCode,
        appName: input.appName,
        targetUrl: input.targetUrl,
      })
      if (data.appCode !== input.appCode || typeof data.entryPath !== 'string' || !data.entryPath.startsWith('/')) {
        throw new SyntaxError()
      }
      return { appCode: input.appCode, entryPath: data.entryPath }
    } catch (error) {
      if (error instanceof LaunchHttpError) {
        throw new ImplantError(502, `工作台发布接口返回 HTTP ${error.status}，请核对工作台日志`)
      }
      if (error instanceof LaunchBusinessError) {
        throw new ImplantError(502, '工作台未接受发布请求，请核对工作台业务日志')
      }
      if (error instanceof SyntaxError) {
        throw new ImplantError(502, '工作台发布回执无效，请先核对应用是否已登记')
      }
      if (error instanceof Error && error.name === 'TimeoutError') {
        throw new ImplantError(504, '工作台发布请求超时，请先核对应用是否已登记')
      }
      throw new ImplantError(502, '工作台发布通信失败，请检查工作台地址和服务状态')
    }
  }
}

/** Hide one planted pack from the console catalog. Services, project files, and data stay untouched. */
export function createCloudLaunchOffline(deploymentId: string, credential: string, request: typeof fetch = fetch,
  offlineUrl = 'https://goocidata.top/api/cloud-launch/offline') {
  deploymentConfig(deploymentId, credential)
  return async (input: { userId: string; appCode: string; targetUrl: string; entryPath: string; releaseId?: string }) => {
    if (!input.userId.trim() || input.userId.length > 128 || !MODULE.test(input.appCode)
      || !input.targetUrl.trim() || !input.entryPath.startsWith('/')) {
      throw new Error('Gooci plant offline failed')
    }
    try {
      const data = await postLaunch(request, offlineUrl, credential, {
        deploymentId,
        userId: input.userId,
        ...('projectId' in input && typeof input.projectId === 'string' ? { projectId: input.projectId } : {}),
        appCode: input.appCode,
        targetUrl: input.targetUrl,
        entryPath: input.entryPath,
      })
      if (data.appCode !== input.appCode || data.entryPath !== input.entryPath || data.hidden !== true) {
        throw new Error()
      }
      return { appCode: input.appCode, entryPath: input.entryPath, hidden: true as const }
    } catch {
      throw new Error('Gooci plant offline failed')
    }
  }
}

/**
 * Local delivery has no workbench service to notify. Keep the offline state transition
 * purely local by echoing a valid receipt without issuing any request.
 */
export function createLocalPlantOffline() {
  return async (input: { userId: string; appCode: string; targetUrl: string; entryPath: string; releaseId?: string }) => {
    return { appCode: input.appCode, entryPath: input.entryPath, hidden: true as const }
  }
}

/** Current customer-visible modules for a logged-in employee. Not retained on the session. */
export function createCloudLaunchAccess(deploymentId: string, credential: string, request: typeof fetch = fetch,
  accessUrl = 'https://goocidata.top/api/cloud-launch/access') {
  deploymentConfig(deploymentId, credential)
  const modulesFor = async (userId: string): Promise<readonly string[]> => {
    if (!userId.trim() || userId.length > 128) throw new Error('Gooci launch access failed')
    try {
      const data = await postLaunch(request, accessUrl, credential, { deploymentId, userId })
      const modules = modulesOf(data.modules)
      if (typeof data.userId !== 'string' || data.userId !== userId || !modules) throw new Error()
      return modules
    } catch {
      throw new Error('Gooci launch access failed')
    }
  }

  const projects: import('./gooci-plant.ts').PlantOptions['projects'] = async (actor, appCode) => {
    const userId = actor.userId
    if (actor.deploymentId !== deploymentId || !userId.trim() || userId.length > 128) throw new CleanupFailure('EMPLOYEE')
    const url = new URL(accessUrl)
    url.searchParams.set('scope', 'plant-projects')
    const action = appCode ? 'create' : 'list'
    const data = await postLaunch(request, url.href, credential, {
      deploymentId, userId, action, ...(appCode ? { appCode } : {}),
    }).catch((error: unknown) => {
      throw new CleanupFailure(error instanceof LaunchHttpError && error.status === 403 ? 'ACCESS' : 'UNAVAILABLE')
    })
    if (data.deploymentId !== deploymentId || data.userId !== userId || data.action !== action
      || typeof data.enterpriseId !== 'string' || !data.enterpriseId.trim() || !Array.isArray(data.projects)) {
      throw new CleanupFailure('UNVERIFIED')
    }
    const bindings = data.projects.map((raw: unknown) => {
      const row = record(raw)
      if (typeof row?.projectId !== 'string' || typeof row.authorId !== 'string' || typeof row.appCode !== 'string') {
        throw new CleanupFailure('UNVERIFIED')
      }
      return { projectId: row.projectId, authorId: row.authorId, appCode: row.appCode }
    })
    return { enterpriseId: data.enterpriseId, projects: bindings }
  }

  // The session identifies the employee, not their role. Decisions never enter the session cache.
  const authorizeCleanup: NonNullable<import('./gooci-plant.ts').PlantOptions['authorizeCleanup']> =
    async (userId, plant, action) => {
      if (plant.deploymentId !== deploymentId || !userId.trim()) return
      const url = new URL(accessUrl)
      url.searchParams.set('scope', 'plant-cleanup')
      const data = await postLaunch(request, url.href, credential, {
        deploymentId, userId, action, projectId: plant.id, appCode: plant.appCode,
        authorId: plant.authorId, reviewerId: plant.reviewerId ?? '', status: plant.status,
        targetUrl: plant.targetUrl ?? '', entryPath: plant.entryPath ?? '',
      }, 'plant-cleanup').catch((error: unknown) => {
        if (error instanceof CleanupFailure) throw error
        throw new CleanupFailure(error instanceof SyntaxError ? 'UNVERIFIED' : 'UNAVAILABLE')
      })
      if (data.deploymentId === deploymentId && data.userId === userId && data.action === action
        && data.projectId === plant.id && data.appCode === plant.appCode
        && typeof data.enterpriseId === 'string' && data.enterpriseId.trim()) return data.enterpriseId
      throw new CleanupFailure('UNVERIFIED')
    }
  return Object.assign(modulesFor, { projects, authorizeCleanup })
}
