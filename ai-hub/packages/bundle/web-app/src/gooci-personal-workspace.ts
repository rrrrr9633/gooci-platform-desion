import { createHash } from 'node:crypto'
import { lstat, mkdir, readdir, realpath } from 'node:fs/promises'
import { join, resolve } from 'node:path'

/** Both identifiers must come from the workbench authorization response and authenticated employee, never the request body. */
export interface WorkspaceOwner {
  readonly enterpriseId: string
  readonly userId: string
}

function key(value: string) {
  if (typeof value !== 'string' || !value.trim()) throw new Error('工作区身份未确认')
  return createHash('sha256').update(value).digest('hex')
}

function segment(value: string) {
  if (typeof value !== 'string' || !/^[\p{L}\p{N}_-][\p{L}\p{N}_ .-]{0,63}$/u.test(value) || /[ .]$/u.test(value)) {
    throw new Error('无效工作区名称')
  }
  return value.normalize('NFC')
}

async function directory(parent: string, name: string, create: boolean) {
  const path = join(parent, name)
  if (create) {
    try { await mkdir(path, { mode: 0o700 }) } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== 'EEXIST') throw error
    }
  }
  if (!(await lstat(path)).isDirectory() || await realpath(path) !== path) throw new Error('工作区目录不可用')
  return path
}

/** Reserve a platform-owned directory outside the selectable personal tree. */
export async function directoryForEmployees(storage: string) {
  return directory(await realpath(resolve(storage)), '.gooci-employees', true)
}

/** The platform owns the parent directories. Mount only the personal root in an isolated worker. */
export async function personalWorkspace(storage: string, owner: WorkspaceOwner) {
  const enterprise = key(owner.enterpriseId)
  const user = key(owner.userId)
  const base = await realpath(resolve(storage))
  const company = await directory(base, enterprise, true)
  const root = await directory(company, user, true)

  async function locate(parts: readonly string[]) {
    if (!Array.isArray(parts) || parts.length > 32) throw new Error('无效工作区层级')
    const names = parts.map(segment)
    let path = root
    for (const name of names) path = await directory(path, name, false)
    return path
  }

  return {
    locate,
    async list(parts: readonly string[]) {
      const entries = await readdir(await locate(parts), { withFileTypes: true })
      return entries.filter(entry => {
        if (!entry.isDirectory()) return false
        try { return segment(entry.name) === entry.name.normalize('NFC') } catch { return false }
      }).map(entry => entry.name.normalize('NFC')).sort()
    },
    async create(parts: readonly string[], name: string) {
      if (parts.length >= 32) throw new Error('工作区层级已达上限')
      const child = segment(name)
      const parent = await locate(parts)
      await mkdir(join(parent, child), { mode: 0o700 })
      return [...parts, child]
    },
  }
}
