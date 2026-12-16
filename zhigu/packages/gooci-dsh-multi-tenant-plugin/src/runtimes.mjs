import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { mkdir, writeFile, realpath, symlink, open, lstat } from 'node:fs/promises'
import { constants } from 'node:fs'
import { join, dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { confinedCommand } from './confinement.mjs'
import { HttpError } from '@gooci/dsh-auth-plugin/http'
import { ModelChannel, ModelChannelError } from './model-channel.mjs'
import { isDeepStrictEqual } from 'node:util'

const packageRoot = fileURLToPath(new URL('../', import.meta.url))
const pluginRoot = resolve(packageRoot, '../..')
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/

// Bootstrap runs in the authenticated parent. Never recursively follow a
// directory that the personal runtime could have replaced with a symlink.
export async function ensureDirectories(root, segments) {
  let path = root
  for (const segment of segments) {
    path = join(path, segment)
    try { await mkdir(path, { mode: 0o700 }) } catch (error) { if (error.code !== 'EEXIST') throw error }
    const info = await lstat(path)
    if (!info.isDirectory() || info.isSymbolicLink()) throw new Error('Personal runtime directory must not be a symbolic link')
  }
  return path
}

/** Preserve managed bootstrap declarations; only trusted platform profiles may retain installed extensions. */
export async function ensureManifest(filename, manifest, { allowExtensions = false } = {}) {
  try { await writeFile(filename, JSON.stringify(manifest), { flag: 'wx', mode: 0o600 }) }
  catch (error) {
    if (error.code !== 'EEXIST') throw error
    const file = await open(filename, constants.O_RDONLY | constants.O_NOFOLLOW)
    try {
      const info = await file.stat()
      if (!info.isFile() || info.nlink !== 1 || info.size > 65536) throw new Error('Invalid personal profile manifest')
      const previous = JSON.parse(await file.readFile('utf8'))
      if (!isDeepStrictEqual(previous, manifest)) {
        const additions = Object.fromEntries(['@gooci/dsh-access-control-plugin', '@gooci/dsh-dashboard-plugin', '@gooci/dsh-apps-plugin']
          .filter(name => manifest.dependencies?.[name]).map(name => [name, manifest.dependencies[name]]))
        const upgraded = { ...previous, dependencies: { ...previous.dependencies, ...additions } }
        const compatibleExtensions = allowExtensions && manifest.name === 'gooci-personal-dsh' && upgraded.name === manifest.name && upgraded.private === true
          && Array.isArray(upgraded.dsh?.profile?.bundles) && upgraded.dsh.profile.bundles.every(name => typeof name === 'string')
          && manifest.dsh.profile.bundles.every(name => upgraded.dsh.profile.bundles.includes(name))
          && Object.entries(manifest.dependencies).every(([name, spec]) => upgraded.dependencies[name] === spec)
        if (!manifest.dependencies?.['@gooci/dsh-access-control-plugin'] || !isDeepStrictEqual(upgraded, manifest) && !compatibleExtensions) throw new Error('Personal profile changed; administrator review is required')
        if (!isDeepStrictEqual(previous, upgraded)) await writeFile(filename, JSON.stringify(upgraded), { mode: 0o600 })
      }
    } finally { await file.close() }
  }
}

export class PersonalRuntimes {
  constructor({ root, harnessRoot, maxRuntimes = 16, startupTimeoutMs = 30000, modelAdministrator, modelPrincipal, accessControl }, logger = console) {
    this.root = resolve(root)
    this.harnessRoot = resolve(harnessRoot)
    this.max = maxRuntimes
    this.timeout = startupTimeoutMs
    this.logger = logger
    this.entries = new Map()
    this.closing = false
    this.starts = new Set()
    this.modelAdministrator = modelAdministrator
    this.modelPrincipal = modelPrincipal
    this.accessControl = accessControl
  }
  async get(principal) {
    if (this.closing) throw new HttpError(503, 'STOPPING', '服务正在关闭。')
    if (![principal.tenantId, principal.userId].every(value => uuid.test(value))) throw new Error('Invalid persisted identity')
    if (!['user', 'superadmin'].includes(principal.role)) throw new Error('Invalid persisted role')
    if (principal.integration && !/^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$/.test(principal.integration.clientId)) throw new Error('Invalid integration identity')
    const key = `${principal.tenantId}:${principal.userId}:${principal.integration ? 'app:' + principal.integration.clientId : 'local'}`
    if (this.entries.has(key)) return this.entries.get(key)
    if (this.entries.size >= this.max) throw new HttpError(503, 'CAPACITY', '当前运行实例达到上限，请联系管理员。')
    const promise = this.start(principal).then(runtime => {
      runtime.exited.then(() => { if (this.entries.get(key) === promise) this.entries.delete(key) })
      return runtime
    }).catch(error => { this.entries.delete(key); throw error })
    this.entries.set(key, promise)
    this.starts.add(promise)
    try { return await promise } finally { this.starts.delete(promise) }
  }
  async start(principal) {
    const policy = await this.accessControl?.snapshot(principal)
    if (policy && !policy.legacyRuntime && !policy.platform) throw new HttpError(503, 'SINGLE_MODE_REQUIRED', '多租户资源授权需要单进程运行模式。')
    // Resolve the administrator before a user consumes the final runtime slot.
    const authority = principal.role === 'user' ? await this.administrator() : undefined
    await mkdir(this.root, { recursive: true, mode: 0o700 })
    this.root = await realpath(this.root)
    const base = await ensureDirectories(this.root, [principal.userId])
    const root = await realpath(base)
    if (root !== base) throw new Error('Personal runtime root must not be a symbolic link')
    const home = join(root, 'dsh'), workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp')
    const profile = join(home, 'profiles/web')
    await ensureDirectories(root, ['dsh', 'profiles', 'web', 'node_modules'])
    await ensureDirectories(root, ['workspaces'])
    await ensureDirectories(root, ['tmp'])
    // DSH uses a directory URL as its synthetic importer. Node/DSH begins
    // finding its package scope at profiles/, one level above web/package.json.
    // Stop that walk inside this user's sandbox: an unreadable package.json in
    // an ancestor (e.g. the OS user's home) disables native profile fallback.
    await ensureManifest(join(home, 'profiles/package.json'), { private: true, type: 'module' })
    const manifest = {
      name: 'gooci-personal-dsh', private: true,
      dsh: { profile: { bundles: ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app'] } },
      dependencies: {},
    }
    const packages = {
      '@deepseek-ai/dsh-base': join(this.harnessRoot, 'packages/bundle/base'),
      '@deepseek-ai/dsh-web-app': join(this.harnessRoot, 'packages/bundle/web-app'),
      '@gooci/dsh-multi-tenant-plugin': packageRoot,
      '@gooci/dsh-ui-plugin': join(pluginRoot, 'packages/gooci-dsh-ui-plugin'),
      '@deepseek-ai/dsh-storage-sqlite': join(this.harnessRoot, 'packages/storage/storage-sqlite'),
    }
    for (const [name, target] of Object.entries(packages)) {
      manifest.dependencies[name] = `link:${target}`
      const link = join(profile, 'node_modules', name)
      await ensureDirectories(join(profile, 'node_modules'), [name.split('/')[0]])
      try { await symlink(target, link, 'dir') }
      catch (error) { if (error.code !== 'EEXIST') throw error; if (await realpath(link) !== await realpath(target)) throw new Error('Invalid personal plugin link') }
    }
    const filename = join(profile, 'package.json')
    // Reuse only the expected manifest. User-controlled configuration executes
    // exclusively inside the confined child, never in the authenticated Host.
    await ensureManifest(filename, manifest)
    const bin = join(this.harnessRoot, 'apps/cli/lib/bin.js')
    const patch = join(packageRoot, 'runtime.patch.yml')
    const args = ['--profile', 'web', '--patch', patch, '--host', '127.0.0.1', '--port', '0', '--no-open']
    const command = await confinedCommand({ root, harnessRoot: this.harnessRoot, pluginRoot, bin, args })
    const child = spawn(command.command, command.args, {
      cwd: workspaceRoot, detached: true, stdio: ['ignore', 'pipe', 'pipe', 'pipe'],
      env: { PATH: `${dirname(process.execPath)}:/usr/bin:/bin:/usr/sbin:/sbin`, LANG: 'en_US.UTF-8', TMPDIR: temp,
        DSH_HOME: home, DSH_TELEMETRY_DISABLED: '1', GOOCI_WORKSPACE_ROOT: workspaceRoot,
        GOOCI_RUNTIME_ROLE: principal.role, GOOCI_MODEL_FD: '3' },
    })
    const models = new ModelChannel(child.stdio[3])
    child.once('exit', () => models.close())
    if (authority) models.serve(async (method, payload, signal, emit) => {
      if (!['catalog', 'resolve', 'stream'].includes(method)) throw new ModelChannelError('MODEL_METHOD_FORBIDDEN')
      if (!await this.modelPrincipal(principal.userId, principal.tenantId)) throw new ModelChannelError('USER_DISABLED')
      // Revocation closes an in-flight upstream call as well as the browser.
      const controller = new AbortController()
      const cancel = () => controller.abort()
      signal.addEventListener('abort', cancel, { once: true })
      if (signal.aborted) cancel()
      let checking = false
      const timer = setInterval(async () => {
        if (checking) return
        checking = true
        try { if (!await this.modelPrincipal(principal.userId, principal.tenantId)) cancel() }
        catch { cancel() } finally { checking = false }
      }, 1000)
      try {
        const admin = await this.administrator()
        for await (const value of admin.models.values(method, payload, controller.signal)) await emit(value)
      } finally { clearInterval(timer); signal.removeEventListener('abort', cancel) }
    })
    let ended = false, output = '', diagnostics = ''
    const exited = new Promise(resolve => child.once('exit', () => { ended = true; resolve() }))
    const stop = async () => {
      if (ended) return
      try { process.kill(-child.pid, 'SIGTERM') } catch (error) { if (error.code !== 'ESRCH') throw error }
      const timer = setTimeout(() => { try { process.kill(-child.pid, 'SIGKILL') } catch (error) { if (error.code !== 'ESRCH') this.logger.error(error) } }, 5000)
      try { await exited } finally { clearTimeout(timer) }
    }
    child.stderr.on('data', chunk => { diagnostics = (diagnostics + chunk).slice(-12000) })
    try {
      const launch = await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error(`Personal DSH startup timed out: ${diagnostics}`)), this.timeout)
        const fail = error => { clearTimeout(timer); reject(error) }
        child.once('error', fail)
        child.once('exit', () => fail(new Error(`Personal DSH exited during startup: ${diagnostics}`)))
        child.stdout.on('data', chunk => {
          output = (output + chunk).slice(-32000)
          const match = output.match(/dsh web: (http:\/\/127\.0\.0\.1:\d+\/\?token=\S+)/)
          if (match) { clearTimeout(timer); resolve(match[1]) }
        })
      })
      // Exchange DSH's launch credential internally; never send it to a browser.
      const response = await fetch(launch, { redirect: 'manual', signal: AbortSignal.timeout(5000) })
      const cookie = response.headers.get('set-cookie')?.split(';')[0]
      await response.arrayBuffer()
      if (response.status !== 303 || !cookie) throw new Error('Personal DSH did not establish its private transport session')
      return { origin: new URL(launch).origin, cookie, stop, exited, root, home, workspaceRoot, pid: child.pid, models }
    } catch (error) {
      await stop()
      this.logger.error(error)
      try {
        await ensureDirectories(root, ['dsh', 'logs'])
        const log = join(home, 'logs', `gooci-startup-${randomUUID()}.log`)
        const details = `${error.stack ?? error}\n\nChild stderr:\n${diagnostics}`.replace(/token=[^\s"']+/g, 'token=[redacted]')
        await writeFile(log, details, { flag: 'wx', mode: 0o600 })
        console.error(`[gooci-dsh] 个人工作空间启动失败，诊断文件：${log}`)
      } catch (diagnosticError) { this.logger.error('Could not save personal startup diagnostics', diagnosticError) }
      throw new HttpError(503, 'RUNTIME_UNAVAILABLE', '个人工作空间启动失败，请查看服务日志。')
    }
  }
  async administrator() {
    const principal = await this.modelAdministrator?.()
    if (principal?.role !== 'superadmin') throw new HttpError(503, 'MODEL_ADMIN_UNAVAILABLE', '管理员模型配置暂不可用。')
    return this.get(principal)
  }
  async modelCatalog(principal) {
    const runtime = principal.role === 'superadmin' ? await this.get(principal) : await this.administrator()
    return runtime.models.request('catalog', {}, AbortSignal.timeout(15000))
  }
  async close() {
    this.closing = true
    const results = await Promise.allSettled([...this.entries.values(), ...this.starts])
    await Promise.all(results.filter(item => item.status === 'fulfilled').map(item => item.value.stop()))
    this.entries.clear()
  }
}
