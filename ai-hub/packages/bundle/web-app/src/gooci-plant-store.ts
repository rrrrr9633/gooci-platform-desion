import { readFileSync } from 'node:fs'
import { mkdir, readFile, rename, writeFile } from 'node:fs/promises'
import { dirname } from 'node:path'

export type PlantStatus = 'draft' | 'submitted' | 'approved' | 'rejected' | 'planted' | 'offline'

export interface PlantRecord {
  readonly id: string
  readonly appCode: string
  readonly appName: string
  readonly sandboxRel: string
  readonly authorId: string
  readonly deploymentId: string
  readonly composeServices?: readonly string[]
  readonly serviceState?: 'running' | 'starting' | 'failed' | 'stopped'
  readonly serviceMessage?: string
  readonly binding?: 'configured' | 'compose' | 'none'
  readonly mode?: 'resident' | 'temporary'
  readonly status: PlantStatus
  readonly fingerprint?: string
  readonly reviewerId?: string
  readonly reviewNote?: string
  readonly suggestedUrl?: string
  readonly targetUrl?: string
  readonly entryPath?: string
  readonly createdAt: string
  readonly updatedAt: string
  /** Only history entries have passed review and workbench registration. */
  readonly staticRelease?: import('./gooci-plant-static.ts').StaticRelease
}

const STATUSES = new Set<PlantStatus>(['draft', 'submitted', 'approved', 'rejected', 'planted', 'offline'])

function asRecord(value: unknown): PlantRecord | undefined {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return undefined
  const row = value as Record<string, unknown>
  if (typeof row.id !== 'string' || typeof row.appCode !== 'string' || typeof row.appName !== 'string'
    || typeof row.sandboxRel !== 'string' || typeof row.authorId !== 'string' || typeof row.deploymentId !== 'string'
    || typeof row.status !== 'string' || !STATUSES.has(row.status as PlantStatus)
    || typeof row.createdAt !== 'string' || typeof row.updatedAt !== 'string') {
    return undefined
  }
  const release = row.staticRelease as PlantRecord['staticRelease']
  if (release !== undefined) {
    const digest = (s: unknown) => typeof s === 'string' && /^[a-f0-9]{64}$/.test(s)
    if (!release || !digest(release.version) || !Array.isArray(release.history)
      || !release.history.every(v => v && digest(v.version) && digest(v.fingerprint)
        && typeof v.reviewerId === 'string' && v.reviewerId.trim() && (v.reviewNote === undefined || typeof v.reviewNote === 'string'))
      || (row.status === 'planted' && !release.history.some(v => v.version === release.version
        && v.fingerprint === row.fingerprint && v.reviewerId === row.reviewerId))) return undefined
  }
  return {
    ...(release ? { staticRelease: release } : {}),
    id: row.id,
    appCode: row.appCode,
    appName: row.appName,
    sandboxRel: row.sandboxRel,
    authorId: row.authorId,
    deploymentId: row.deploymentId,
    status: row.status as PlantStatus,
    ...(row.mode === 'resident' ? { mode: 'resident' as const } : {}),
    ...(Array.isArray(row.composeServices) && row.composeServices.every(s => typeof s === 'string')
      ? { composeServices: row.composeServices as string[] } : {}),
    ...(typeof row.fingerprint === 'string' ? { fingerprint: row.fingerprint } : {}),
    ...(typeof row.reviewerId === 'string' ? { reviewerId: row.reviewerId } : {}),
    ...(typeof row.reviewNote === 'string' ? { reviewNote: row.reviewNote } : {}),
    ...(typeof row.targetUrl === 'string' ? { targetUrl: row.targetUrl } : {}),
    ...(typeof row.entryPath === 'string' ? { entryPath: row.entryPath } : {}),
    createdAt: row.createdAt,
    updatedAt: row.updatedAt,
  }
}

export async function loadPlantStore(path: string): Promise<PlantRecord[]> {
  try {
    const raw: unknown = JSON.parse(await readFile(path, 'utf8'))
    return parsePlants(raw)
  } catch {
    return []
  }
}

/** Synchronous read for building the model-visible plant catalog prompt. */
export function loadPlantStoreSync(path: string): PlantRecord[] {
  try {
    const raw: unknown = JSON.parse(readFileSync(path, 'utf8'))
    return parsePlants(raw)
  } catch {
    return []
  }
}

function parsePlants(raw: unknown): PlantRecord[] {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return []
  const plants = (raw as { plants?: unknown }).plants
  if (!Array.isArray(plants)) return []
  return plants.flatMap((row) => {
    const plant = asRecord(row)
    return plant ? [plant] : []
  })
}

export async function savePlantStore(path: string, plants: readonly PlantRecord[]): Promise<void> {
  await mkdir(dirname(path), { recursive: true })
  const tmp = `${path}.${process.pid}.tmp`
  await writeFile(tmp, `${JSON.stringify({ version: 1, plants }, null, 2)}\n`, 'utf8')
  await rename(tmp, path)
}
