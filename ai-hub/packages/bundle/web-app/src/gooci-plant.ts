import { createHash } from 'node:crypto'
import { CleanupFailure } from './gooci-cloud-launch.ts'
import { rm } from 'node:fs/promises'
import { createPlantSandbox, fingerprintSandbox, PlantError, readPlantPack, resolvePlantDir } from './gooci-plant-sandbox.ts'
import { loadPlantStore, savePlantStore, type PlantRecord } from './gooci-plant-store.ts'

export { PlantError } from './gooci-plant-sandbox.ts'
export type { PlantRecord, PlantStatus } from './gooci-plant-store.ts'

const APP_CODE = /^EXT_[A-Z0-9_]{1,32}$/
const APP_NAME = /^[\p{L}\p{N}][\p{L}\p{N} _.-]{0,79}$/u
const RESERVED = new Set([
  'AI_HUB',
  'APP_EQKB',
  'APP_SAFETY',
  'APP_RDKB',
  'APP_APS',
  'APP_VOUCHER',
  'APP_RECON',
  'EXT_YANWEI_ARCHIVE',
  'EXT_YANWEI_QUALITY',
  'EXT_YANWEI_ORDER',
  'EXT_YANWEI_REPORT',
])

export interface PlantActor {
  readonly userId: string
  readonly deploymentId: string
}

export interface ProjectBinding {
  readonly projectId: string
  readonly authorId: string
  readonly appCode: string
}

export interface PlantImplant {
  (input: {
    projectId: string
    userId: string
    appCode: string
    appName: string
    targetUrl: string
  }): Promise<{ appCode: string; entryPath: string }>
}

export interface PlantOfflineRequest {
  readonly projectId: string
  readonly userId: string
  readonly appCode: string
  readonly targetUrl: string
  readonly entryPath: string
  readonly releaseId?: string
}

export interface PlantOptions {
  /** The workbench allocates IDs on creation; otherwise it lists bindings for the current employee. */
  readonly projects: (actor: PlantActor, code?: string) => Promise<{ enterpriseId: string; projects: readonly ProjectBinding[] }>
  readonly workspaceRoot: string
  readonly storePath: string
  readonly implant: PlantImplant
  readonly offline?: (input: PlantOfflineRequest) => Promise<{ appCode: string; entryPath: string; hidden: true }>
  /** Set only when the isolated loopback pilot route is mounted. */
  readonly staticPilot?: import('./gooci-plant-static.ts').StaticPilot
  readonly services?: ReturnType<typeof import('./gooci-plant-services.ts').plantServices>
  /** Resolve a single cleanup operation to the enterprise proven by the workbench, or deny. */
  readonly authorizeCleanup?: (userId: string, plant: PlantRecord, action: 'offline' | 'unmanage' | 'remove') => Promise<string | undefined>
  readonly selfReview: boolean
  readonly now?: () => Date
}

function assertAppCode(value: string): string {
  const appCode = value.trim()
  if (!APP_CODE.test(appCode) || RESERVED.has(appCode) || appCode.startsWith('EXT_YANWEI_')) {
    throw new PlantError(400, '模块代码须为 EXT_ 开头的新码，不能占用延伟或中台目录')
  }
  return appCode
}

function assertAppName(value: string): string {
  const appName = value.trim()
  if (!APP_NAME.test(appName)) throw new PlantError(400, '模块名称不可用')
  return appName
}

function assertTarget(value: string): string {
  const targetUrl = value.trim()
  if (targetUrl.length < 8 || targetUrl.length > 300) throw new PlantError(400, '目标地址不可用')
  let url: URL
  try {
    url = new URL(targetUrl)
  } catch {
    throw new PlantError(400, '目标地址不可用')
  }
  const loopback = url.hostname === '127.0.0.1' || url.hostname === 'localhost' || url.hostname === '::1'
  if (loopback && url.protocol === 'http:') return url.href
  if (url.protocol === 'https:') return url.href
  throw new PlantError(400, '目标地址须为本机 http://127.0.0.1 或公网 https')
}

/** Generate, isolate, review, then implant. Catalog writes happen only on publish. */
export function createGoociPlants(options: PlantOptions) {
  const now = options.now ?? (() => new Date())

  async function load(): Promise<PlantRecord[]> {
    return loadPlantStore(options.storePath)
  }

  async function save(plants: PlantRecord[]): Promise<void> {
    await savePlantStore(options.storePath, plants)
  }

  function owned(plant: PlantRecord, actor: PlantActor, owners: ReadonlyMap<string, ProjectBinding>): boolean {
    const owner = owners.get(plant.id)
    return !!owner && owner.authorId === plant.authorId && owner.appCode === plant.appCode
      && plant.deploymentId === actor.deploymentId && plant.sandboxRel === `.gooci-plants/${plant.id}`
  }

  async function registry(actor: PlantActor, code?: string) {
    if (!actor.userId.trim() || !actor.deploymentId.trim() || !options.projects) throw new PlantError(403, '未核实工作台员工身份')
    try {
      const result = await options.projects(actor, code)
      const owners = new Map<string, ProjectBinding>()
      for (const row of result.projects) {
        if (!/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(row.projectId) || owners.has(row.projectId)
          || !row.authorId.trim() || !APP_CODE.test(row.appCode)) throw new Error()
        owners.set(row.projectId, row)
      }
      if (!result.enterpriseId.trim() || (code && (owners.size !== 1 || result.projects[0]?.appCode !== code
        || result.projects[0]?.authorId !== actor.userId))) throw new Error()
      return owners
    } catch (error) {
      if (error instanceof CleanupFailure) throw new PlantError(error.status, error.message)
      throw new PlantError(503, '工作台项目归属暂时无法核验')
    }
  }

  async function requirePlant(id: string, actor: PlantActor): Promise<{ plants: PlantRecord[]; plant: PlantRecord; index: number }> {
    const plants = await load()
    const index = plants.findIndex((row) => row.id === id)
    const plant = index < 0 ? undefined : plants[index]
    if (!plant || plant.deploymentId !== actor.deploymentId || plants.some((row, i) => i !== index && row.id === id)
      || !owned(plant, actor, await registry(actor))) throw new PlantError(404, '找不到这份生成')
    return { plants, plant, index }
  }

  function stamp(plant: PlantRecord, patch: { [K in keyof PlantRecord]?: PlantRecord[K] | undefined }): PlantRecord {
    const next = { ...plant, ...patch, updatedAt: now().toISOString() } as Record<string, unknown>
    for (const key of Object.keys(next)) {
      if (next[key] === undefined) delete next[key]
    }
    return next as unknown as PlantRecord
  }

  function assertFresh(plant: PlantRecord, updatedAt: string): void {
    if (plant.updatedAt !== updatedAt) throw new PlantError(409, '记录已被更新，请刷新列表后重试')
  }

  function canOperate(plant: PlantRecord, actor: PlantActor): boolean {
    return plant.authorId === actor.userId || plant.reviewerId === actor.userId
  }

  // Authorization is per operation, independent of review and publication rights.
  async function cleanup<T>(plant: PlantRecord, actor: PlantActor, action: 'offline' | 'unmanage' | 'remove',
    perform: () => Promise<T>): Promise<T> {
    const original = canOperate(plant, actor)
    const role = original ? (actor.userId === plant.authorId ? 'author' : 'reviewer') : 'enterprise-admin'
    let enterpriseId: string | undefined
    const reference = (kind: string, id: string) => createHash('sha256')
      .update(JSON.stringify([plant.deploymentId, kind, id])).digest('hex').slice(0, 32)
    const audit = async (result: 'denied' | 'started' | 'failed' | 'completed', reason?: CleanupFailure['reason']) => {
      const { appendFile } = await import('node:fs/promises')
      const entry = {
        at: now().toISOString(), action, result, role: result === 'denied' ? 'unverified' : role, reason,
        actorRef: reference('actor', actor.userId), projectRef: reference('project', plant.id),
        enterpriseRef: enterpriseId && result !== 'denied' ? reference('enterprise', enterpriseId) : undefined,
        status: plant.status, mode: plant.mode,
      }
      await appendFile(`${options.storePath}.audit.jsonl`, `${JSON.stringify(entry)}\n`, { mode: 0o600 })
    }
    if (!original) {
      if (options.authorizeCleanup && actor.userId.trim() && plant.authorId.trim()
        && (plant.status === 'draft' || ((plant.status === 'planted' || plant.status === 'offline')
          && plant.targetUrl?.trim() && plant.entryPath === `/workbench/ext/${plant.appCode}`))
        && /^[a-f0-9-]{36}$/.test(plant.id)
        && plant.sandboxRel === `.gooci-plants/${plant.id}`) {
        try {
          enterpriseId = await options.authorizeCleanup(actor.userId, plant, action)
        } catch (error) {
          const failure = error instanceof CleanupFailure ? error : new CleanupFailure('UNVERIFIED')
          await audit('denied', failure.reason)
          throw new PlantError(failure.status, failure.message)
        }
      }
      if (typeof enterpriseId !== 'string' || !enterpriseId.trim()) {
        const failure = new CleanupFailure(options.authorizeCleanup ? 'OWNERSHIP' : 'UNVERIFIED')
        await audit('denied', failure.reason)
        throw new PlantError(failure.status, failure.message)
      }
    }
    await audit('started')
    try {
      const current = await requirePlant(plant.id, actor)
      assertFresh(current.plant, plant.updatedAt)
      const result = await perform()
      await audit('completed')
      return result
    } catch (error) {
      await audit('failed')
      throw error
    }
  }

  async function managed(id: string, actor: PlantActor) {
    const services = options.services
    if (!services) throw new PlantError(409, '未启用项目托管')
    const { plant } = await requirePlant(id, actor)
    if (!canOperate(plant, actor)) throw new PlantError(403, '只有作者或审核人可以操作运行实例')
    if (plant.mode !== 'resident') throw new PlantError(409, '该项目未托管')
    return { services, plant }
  }

  async function checkPilot(plant: PlantRecord, actor: PlantActor) {
    const pilot = options.staticPilot
    if (!pilot || !options.offline || pilot.deploymentId !== plant.deploymentId || pilot.projectId !== plant.id
      || pilot.appCode !== plant.appCode || !pilot.enterpriseId.trim() || plant.mode === 'resident'
      || (await options.projects(actor)).enterpriseId !== pilot.enterpriseId) {
      throw new PlantError(403, '静态发布仅用于已配置独立来源且未绑定容器的试点项目')
    }
  }

  async function install(plants: PlantRecord[], index: number, approved: PlantRecord, actor: PlantActor) {
    const release = approved.staticRelease
    const { reviewerId, fingerprint, appCode, appName, id } = approved
    if (!release || !reviewerId || !fingerprint) throw new PlantError(409, '缺少静态审核版本')
    const { staticFile } = await import('./gooci-plant-static.ts')
    const version = { version: release.version, fingerprint, reviewerId,
      ...(approved.reviewNote ? { reviewNote: approved.reviewNote } : {}) }
    await staticFile(options.storePath, approved, version, '/', options.staticPilot)
    const targetUrl = `http://127.0.0.1:8888/gooci/local-pilot/${id}/`
    const entryPath = `/workbench/ext/${appCode}`
    const history = [version, ...release.history.filter(v => v.version !== release.version)]
    const next = stamp(approved, { status: 'planted', targetUrl, entryPath,
      staticRelease: { version: release.version, history } })
    // Nothing is visible through the pilot until registration and the atomic store replacement both succeed.
    try {
      const receipt = await options.implant({ userId: actor.userId, projectId: id, appCode, appName, targetUrl })
      if (receipt.appCode !== appCode || receipt.entryPath !== entryPath) throw new PlantError(502, '登记回执不匹配')
      await staticFile(options.storePath, approved, version, '/', options.staticPilot)
      plants[index] = next
      await save(plants)
      return next
    } catch {
      try { await hideEntry(next, actor) } catch {
        throw new PlantError(503, '静态版本未激活，工作台登记状态不明，请核对入口后再重试')
      }
      throw new PlantError(502, '登记未完成，已撤销工作台入口；可重试审核通过')
    }
  }

  const operations = {
    /** A rollback only changes the local pointer behind the same registered workbench entry. */
    async rollback(id: string, actor: PlantActor, input: { version: string; updatedAt: string }) {
      const { plants, plant, index } = await requirePlant(id, actor)
      if (!canOperate(plant, actor)) throw new PlantError(403, '只有作者或审核人可以回退')
      await checkPilot(plant, actor)
      const release = plant.staticRelease
      const old = release?.history.find(v => v.version === input.version)
      if (!release || !old || plant.status !== 'planted' || plant.entryPath !== `/workbench/ext/${plant.appCode}`
        || plant.targetUrl !== `http://127.0.0.1:8888/gooci/local-pilot/${id}/`) throw new PlantError(409, '无可回退的上线版本')
      const { staticFile } = await import('./gooci-plant-static.ts')
      await staticFile(options.storePath, plant, old, '/', options.staticPilot)
      if (old.version === release.version) return plant
      assertFresh(plant, input.updatedAt)
      const next = stamp(plant, { fingerprint: old.fingerprint, reviewerId: old.reviewerId, reviewNote: old.reviewNote,
        staticRelease: { version: old.version, history: release.history } })
      plants[index] = next
      await save(plants)
      return next
    },
    watchServices: () => options.services?.watch(load, options.workspaceRoot) ?? (() => {}),
    /** The trusted host must await the full request, including streaming, before releasing the lease. */
    async withRuntime<T>(id: string, actor: PlantActor, task: () => Promise<T>) {
      const { services, plant } = await managed(id, actor)
      return services.withRuntime(plant, options.workspaceRoot, task)
    },
    /** Reject new work and wait for existing leases before stopping an on-demand project. */
    async sleep(id: string, actor: PlantActor) {
      const { services, plant } = await managed(id, actor)
      await services.sleep(plant, options.workspaceRoot)
      return services.view(plant)
    },
    async setMode(id: string, actor: PlantActor, mode: 'temporary' | 'resident') {
      const services = options.services
      if (!services) throw new PlantError(409, '未启用项目托管')
      return services.serial(async () => {
        const { plants, plant, index } = await requirePlant(id, actor)
        if (mode === 'temporary' && plant.mode === 'resident') {
          return cleanup(plant, actor, 'unmanage', async () => {
            const current = await requirePlant(id, actor)
            assertFresh(current.plant, plant.updatedAt)
            const next = stamp(current.plant, { mode, composeServices: undefined })
            current.plants[current.index] = next
            await save(current.plants)
            await services.sync(next, options.workspaceRoot)
            return services.view(next)
          })
        }
        if (!canOperate(plant, actor)) throw new PlantError(403, '只有作者或审核人可以开启托管，企业管理员仅可解除本企业项目托管')
        if (mode === 'resident' && plant.staticRelease) {
          throw new PlantError(409, '已绑定静态版本的项目不能切换到容器托管')
        }
        const group = mode === 'resident' && !services.containers(plant)
          ? await services.discover(plant, options.workspaceRoot) : undefined
        if (mode === 'resident' && !services.containers(plant) && !group) {
          throw new PlantError(409, `无法绑定 ${plant.appCode.toLowerCase().replaceAll('_', '-')}，请核对 Docker、Compose 项目名、项目沙箱根目录与服务清单。未改变运行模式。`)
        }
        const next = stamp(plant, { mode, composeServices: group?.services })
        plants[index] = next
        await save(plants)
        await services.sync(next, options.workspaceRoot)
        return services.view(next)
      })
    },
    async list(actor: PlantActor): Promise<PlantRecord[]> {
      const owners = await registry(actor)
      const rows = await load()
      const seen = new Set<string>()
      for (const row of rows) {
        if (seen.has(row.id)) owners.delete(row.id)
        seen.add(row.id)
      }
      return rows.filter(row => owned(row, actor, owners)).map(row => options.services?.view(row) ?? row)
    },

    /** Resolve a writable project root only for its verified author, never through a link. */
    async developmentRoot(id: string, actor: PlantActor) {
      const { plant } = await requirePlant(id, actor)
      if (plant.authorId !== actor.userId) throw new PlantError(404, '未找到可开发的项目')
      if (!['draft', 'rejected', 'offline'].includes(plant.status)) {
        throw new PlantError(409, '该项目当前不可开发，未修改项目状态')
      }
      const { realpath, stat } = await import('node:fs/promises')
      const { join } = await import('node:path')
      const workspacePath = join(await realpath(options.workspaceRoot), '.gooci-plants', plant.id)
      if (await realpath(workspacePath).catch(() => undefined) !== workspacePath
        || !(await stat(workspacePath)).isDirectory()) throw new PlantError(409, '项目工作区不可用')
      return { id: plant.id, appCode: plant.appCode, sandboxRel: plant.sandboxRel, workspacePath }
    },

    async get(id: string, actor: PlantActor): Promise<PlantRecord> {
      const { plant } = await requirePlant(id, actor)
      const view = options.services?.view(plant) ?? plant
      const suggestedUrl = plant.status === 'approved' && canOperate(plant, actor)
        ? await options.services?.frontendUrl(plant, options.workspaceRoot) : undefined
      return suggestedUrl ? { ...view, suggestedUrl } : view
    },

    async create(actor: PlantActor, input: { appCode: string; appName: string; persistence?: 'postgresql17' }): Promise<PlantRecord> {
      if (input.persistence !== undefined && input.persistence !== 'postgresql17') {
        throw new PlantError(400, '不支持的持久化类型')
      }
      const appCode = assertAppCode(input.appCode)
      const appName = assertAppName(input.appName)
      const plants = await load()
      if (plants.some((row) => row.deploymentId === actor.deploymentId && row.appCode === appCode && row.status !== 'rejected')) {
        throw new PlantError(409, '该模块代码暂不可用')
      }
      const [id] = (await registry(actor, appCode)).keys()
      if (!id || plants.some(row => row.id === id)) throw new PlantError(409, '工作台项目编号不可用')
      const sandboxRel = await createPlantSandbox(options.workspaceRoot, id, appCode, appName, input.persistence)
      const createdAt = now().toISOString()
      const plant: PlantRecord = {
        id,
        appCode,
        appName,
        sandboxRel,
        authorId: actor.userId,
        deploymentId: actor.deploymentId,
        status: 'draft',
        createdAt,
        updatedAt: createdAt,
      }
      plants.push(plant)
      await save(plants)
      return plant
    },

    async submit(id: string, actor: PlantActor): Promise<PlantRecord> {
      const { plants, plant, index } = await requirePlant(id, actor)
      if (plant.authorId !== actor.userId) throw new PlantError(403, '只有作者可以提交审核')
      if (plant.status !== 'draft' && plant.status !== 'rejected' && plant.status !== 'offline') {
        throw new PlantError(409, '只有草稿、退回件或已下线的生成可以提交审核')
      }
      const pack = await readPlantPack(options.workspaceRoot, plant.sandboxRel)
      if (pack.appCode !== plant.appCode) throw new PlantError(400, 'pack.json 的 appCode 必须与登记代码一致')
      const fingerprint = await fingerprintSandbox(options.workspaceRoot, plant.sandboxRel)
      let staticRelease = plant.staticRelease
      if (pack.hosting === 'static') {
        await checkPilot(plant, actor)
        const { buildStatic } = await import('./gooci-plant-static.ts')
        const version = await buildStatic(options.workspaceRoot, options.storePath, plant, fingerprint, options.staticPilot)
        if (await fingerprintSandbox(options.workspaceRoot, plant.sandboxRel) !== fingerprint) {
          throw new PlantError(409, '打包期间沙箱发生变化，请重新提交')
        }
        staticRelease = { version, history: plant.staticRelease?.history ?? [] }
      } else if (staticRelease) {
        throw new PlantError(409, '静态项目不能直接改为外部地址发布')
      }
      const next = stamp(plant, { status: 'submitted', fingerprint, staticRelease, reviewerId: undefined, reviewNote: undefined })
      plants[index] = next
      await save(plants)
      return next
    },

    async review(id: string, actor: PlantActor, input: { decision: string; note?: string; version?: string }): Promise<PlantRecord> {
      const { plants, plant, index } = await requirePlant(id, actor)
      const decision = input.decision.trim()
      const note = input.note?.trim() || undefined
      if (plant.staticRelease && input.version !== plant.staticRelease.version) throw new PlantError(409, '请确认当前静态版本再审核')
      if (plant.staticRelease && plant.status === 'planted' && decision === 'approve'
        && plant.reviewerId === actor.userId && plant.reviewNote === note) return plant
      if (plant.status !== 'submitted') throw new PlantError(409, '只有待审核件可以审')
      if (plant.authorId === actor.userId && !options.selfReview) {
        throw new PlantError(403, '作者不能审自己的生成')
      }
      const fingerprint = await fingerprintSandbox(options.workspaceRoot, plant.sandboxRel)
      if (fingerprint !== plant.fingerprint) throw new PlantError(409, '沙箱在提交后被改过，请作者重新提交')
      let next: PlantRecord
      if (decision === 'approve') {
        next = stamp(plant, { status: 'approved', reviewerId: actor.userId, reviewNote: note })
        if (plant.staticRelease) {
          await checkPilot(plant, actor)
          // Approval may only activate the sealed submission. Missing artifacts require a fresh submission.
          return install(plants, index, next, actor)
        }
      } else if (decision === 'reject') {
        next = stamp(plant, {
          status: 'rejected',
          reviewerId: actor.userId,
          reviewNote: note,
          fingerprint: undefined,
        })
      } else {
        throw new PlantError(400, '审核结论只能是 approve 或 reject')
      }
      plants[index] = next
      await save(plants)
      return next
    },

    async withdraw(id: string, actor: PlantActor): Promise<PlantRecord> {
      const { plants, plant, index } = await requirePlant(id, actor)
      if (plant.authorId !== actor.userId) throw new PlantError(403, '只有作者可以撤回')
      if (plant.status !== 'submitted') throw new PlantError(409, '只有待审核件可以撤回')
      const next = stamp(plant, { status: 'draft', fingerprint: undefined, reviewerId: undefined, reviewNote: undefined })
      plants[index] = next
      await save(plants)
      return next
    },

    async publish(id: string, actor: PlantActor, input: { targetUrl: string }): Promise<PlantRecord> {
      const { plants, plant, index } = await requirePlant(id, actor)
      if (plant.status !== 'approved') throw new PlantError(409, '只有审核通过的生成可以上线')
      if (plant.reviewerId !== actor.userId && plant.authorId !== actor.userId) {
        throw new PlantError(403, '只有作者或审核人可以上线')
      }
      const fingerprint = await fingerprintSandbox(options.workspaceRoot, plant.sandboxRel)
      if (fingerprint !== plant.fingerprint) throw new PlantError(409, '沙箱在审核后被改过，请重新提交审核')
      const targetUrl = assertTarget(input.targetUrl)
      const implanted = await options.implant({
        userId: actor.userId, projectId: plant.id,
        appCode: plant.appCode,
        appName: plant.appName,
        targetUrl,
      })
      const next = stamp(plant, { status: 'planted', targetUrl, entryPath: implanted.entryPath })
      plants[index] = next
      await save(plants)
      return next
    },

    async revoke(id: string, actor: PlantActor, input: { updatedAt: string }): Promise<PlantRecord> {
      const { plants, plant, index } = await requirePlant(id, actor)
      if (plant.status !== 'approved') throw new PlantError(409, '只有审核通过的记录可以撤销')
      if (!canOperate(plant, actor)) throw new PlantError(403, '只有作者或审核人可以撤销审核')
      assertFresh(plant, input.updatedAt)
      const next = stamp(plant, {
        status: 'draft', fingerprint: undefined, reviewerId: undefined, reviewNote: undefined,
      })
      plants[index] = next
      await save(plants)
      return next
    },

    async offline(id: string, actor: PlantActor, input: { updatedAt: string }): Promise<PlantRecord> {
      const { plant } = await requirePlant(id, actor)
      return cleanup(plant, actor, 'offline', async () => {
        assertFresh(plant, input.updatedAt)
        if (plant.status !== 'planted') throw new PlantError(409, '只有已上线的记录可以下线')
        await hideEntry(plant, actor)
        const current = await requirePlant(id, actor)
        assertFresh(current.plant, plant.updatedAt)
        const next = stamp(current.plant, { status: 'offline' })
        current.plants[current.index] = next
        await save(current.plants)
        return next
      })
    },

    async remove(id: string, actor: PlantActor, input: { updatedAt: string }): Promise<{ id: string }> {
      const { plant } = await requirePlant(id, actor)
      return cleanup(plant, actor, 'remove', async () => {
        assertFresh(plant, input.updatedAt)
        if (plant.sandboxRel !== `.gooci-plants/${plant.id}` || !/^[a-f0-9-]{36}$/.test(plant.id)) {
          throw new PlantError(409, '项目沙箱与登记编号不匹配，无法删除')
        }
        if (plant.status === 'planted') await hideEntry(plant, actor)
        const current = await requirePlant(id, actor)
        assertFresh(current.plant, plant.updatedAt)
        await rm(resolvePlantDir(options.workspaceRoot, plant.sandboxRel), { recursive: true, force: true })
        current.plants.splice(current.index, 1)
        await save(current.plants)
        return { id }
      })
    },
  }

  // Catalog replacement is whole-file; serialize mutations across projects, not runtime leases.
  let tail: Promise<void> = Promise.resolve()
  function serial<A extends unknown[], T>(action: (...args: A) => Promise<T>) {
    return (...args: A) => {
      const result = tail.then(() => action(...args))
      tail = result.then(() => {}, () => {})
      return result
    }
  }
  return {
    ...operations,
    create: serial(operations.create), setMode: serial(operations.setMode), submit: serial(operations.submit),
    review: serial(operations.review), withdraw: serial(operations.withdraw), revoke: serial(operations.revoke),
    publish: serial(operations.publish), offline: serial(operations.offline), remove: serial(operations.remove),
    rollback: serial(operations.rollback),
  }

  async function hideEntry(plant: PlantRecord, actor: PlantActor) {
    if (!options.offline) throw new PlantError(503, '工作台下线能力未接入')
    if (!plant.targetUrl || !plant.entryPath) throw new PlantError(409, '上线信息不完整，无法下线')
    const receipt = await options.offline({
      userId: actor.userId, projectId: plant.id,
      appCode: plant.appCode,
      targetUrl: plant.targetUrl,
      entryPath: plant.entryPath,
    })
    if (receipt.appCode !== plant.appCode || receipt.entryPath !== plant.entryPath || receipt.hidden !== true) {
      throw new PlantError(502, '工作台下线回执不匹配')
    }
  }
}
