import { createHash, randomUUID } from 'node:crypto'
import { constants } from 'node:fs'
import { link, lstat, mkdir, open, readdir, realpath, unlink, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { PlantError, resolvePlantDir } from './gooci-plant-sandbox.ts'
import type { PlantRecord } from './gooci-plant-store.ts'
import { pilotMime } from './gooci-pilot-page.ts'

export interface StaticPilot {
  deploymentId: string
  projectId: string
  enterpriseId: string
  appCode: string
  formReviewerId?: string
}

export interface StaticVersion {
  version: string
  fingerprint: string
  reviewerId: string
  reviewNote?: string
}

export interface StaticRelease {
  version: string
  history: readonly StaticVersion[]
}

export const digestPattern = /^[a-f0-9]{64}$/
const maxFile = 4 * 1024 * 1024
const maxTotal = 16 * 1024 * 1024
const archiveLimit = 24 * 1024 * 1024
const sha = (data: Buffer) => createHash('sha256').update(data).digest('hex')

function invalid(): never {
  throw new PlantError(409, '静态包不可用：请核对入口、资源类型、大小、链接和版本完整性')
}

/** Never follow a final symlink, read devices or accept hard-linked source files. */
async function bytes(path: string, limit: number) {
  const stat = await lstat(path)
  if (!stat.isFile() || stat.nlink !== 1 || stat.size > limit || await realpath(path) !== path) invalid()
  const handle = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK)
  try {
    const opened = await handle.stat()
    if (opened.ino !== stat.ino || opened.dev !== stat.dev || opened.nlink !== 1) invalid()
    const data = Buffer.alloc(stat.size + 1)
    let offset = 0
    while (offset < data.length) {
      const read = await handle.read(data, offset, data.length - offset, offset)
      if (!read.bytesRead) break
      offset += read.bytesRead
    }
    if (offset !== stat.size) invalid()
    return data.subarray(0, offset)
  } finally { await handle.close() }
}

function scope(p: PlantRecord, fingerprint: string) {
  return JSON.stringify(['static-v1', p.deploymentId, p.id, p.authorId, p.appCode, fingerprint])
}

function directory(store: string) {
  return resolve(`${store}.static`)
}

function formBinding(pilot: StaticPilot | undefined, p: PlantRecord) {
  const employee = pilot?.formReviewerId
  if (!pilot || !employee?.trim() || employee.trim() !== employee || employee.length > 128 || /\p{Cc}/u.test(employee)
    || !pilot.enterpriseId.trim() || pilot.deploymentId !== p.deploymentId || pilot.projectId !== p.id
    || pilot.appCode !== p.appCode) invalid()
  return sha(Buffer.from(JSON.stringify([pilot.enterpriseId, employee])))
}

/** Packages either a fixed dist tree or a platform-rendered form. No customer build commands. */
export async function buildStatic(root: string, store: string, p: PlantRecord, fingerprint: string, pilot?: StaticPilot) {
  const source = resolvePlantDir(await realpath(root), p.sandboxRel)
  const dist = join(source, 'dist')
  const files: Record<string, string> = Object.create(null)
  let count = 0
  let total = 0
  async function collect(dir: string, prefix: string) {
    if (await realpath(dir) !== dir || !(await lstat(dir)).isDirectory()) invalid()
    for (const name of (await readdir(dir)).sort()) {
      const path = join(dir, name)
      const resource = `${prefix}/${name}`
      if (++count > 512 || resource.length > 512) invalid()
      if ((await lstat(path)).isDirectory()) {
        if (!/^\/(?:assets|static)(?:\/[a-zA-Z0-9_-]+)*$/.test(resource)) invalid()
        await collect(path, resource)
      } else {
        const key = resource === '/index.html' ? '/' : resource
        if (!pilotMime(key) || key.startsWith('/api/')) invalid()
        const data = await bytes(path, Math.min(maxFile, maxTotal - total))
        total += data.length
        files[key] = data.toString('base64')
      }
    }
  }
  try {
    const pack = JSON.parse((await bytes(join(source, 'pack.json'), 65536)).toString())
    if (pack.hosting !== 'static' || pack.entry !== '/' || pack.appCode !== p.appCode
      || pack.protocol !== 'gooci.mod/v1' || 'build' in pack || 'scripts' in pack || 'command' in pack) invalid()
    if (Object.hasOwn(pack, 'form')) {
      const { formPage } = await import('./gooci-form-schema.ts')
      if ((await readdir(source)).some(name => name !== 'pack.json' && name !== 'AGENTS.md')) invalid()
      files['@binding'] = formBinding(pilot, p)
      // These keys cannot be supplied by dist: resource names always start with a slash.
      files['@form'] = Buffer.from(JSON.stringify(pack.form)).toString('base64')
      files['/'] = Buffer.from(formPage(pack)).toString('base64')
    } else {
      await collect(dist, '')
    }
    const archive = Buffer.from(JSON.stringify({ scope: scope(p, fingerprint), files }))
    const version = sha(archive)
    const home = directory(store)
    await mkdir(home, { recursive: true, mode: 0o700 })
    if ((await lstat(home)).isSymbolicLink()) invalid()
    const base = await realpath(home)
    const temp = join(base, randomUUID())
    await writeFile(temp, archive, { flag: 'wx', mode: 0o400 })
    try {
      await link(temp, join(base, version)).catch((e: NodeJS.ErrnoException) => {
        if (e.code !== 'EEXIST') throw e
      })
    } finally { await unlink(temp) }
    await staticFile(store, p, { version, fingerprint }, '/', pilot)
    return version
  } catch { return invalid() }
}

/** Probe and distribution verify the entire immutable artifact, not the live sandbox. */
export async function staticFile(store: string, p: PlantRecord, release: Pick<StaticVersion, 'version' | 'fingerprint'>,
  path: string, pilot?: StaticPilot): Promise<Buffer | undefined> {
  try {
    if (!digestPattern.test(release.version) || !digestPattern.test(release.fingerprint)) invalid()
    const home = directory(store)
    if ((await lstat(home)).isSymbolicLink()) invalid()
    const data = await bytes(join(await realpath(home), release.version), archiveLimit)
    if (sha(data) !== release.version) invalid()
    const bundle = JSON.parse(data.toString()) as { scope: string; files: Record<string, string> }
    if (bundle.scope !== scope(p, release.fingerprint) || !bundle.files['/']
      || !Buffer.from(bundle.files['/'], 'base64').toString('utf8').trim()) invalid()
    if (Object.hasOwn(bundle.files, '@form') && bundle.files['@binding'] !== formBinding(pilot, p)) invalid()
    // The internal key is not an HTTP resource. Only sealed form packages contain this declaration.
    if (path === '@form' && Object.hasOwn(bundle.files, path)) return Buffer.from(bundle.files[path]!, 'base64')
    if (!pilotMime(path) || path.startsWith('/api/') || !Object.hasOwn(bundle.files, path)) return
    return Buffer.from(bundle.files[path]!, 'base64')
  } catch { return invalid() }
}
