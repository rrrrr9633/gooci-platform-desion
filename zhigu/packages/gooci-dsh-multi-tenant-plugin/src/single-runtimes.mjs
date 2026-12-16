import { mkdir, realpath, symlink, writeFile, lstat, readdir } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { duplexPair } from 'node:stream'
import { randomUUID } from 'node:crypto'
import { boot, loadOverlayPatches, loadOptionalPatches, loadProfileDirectory, createProfileResolutionGeneration, initProfile } from '@deepseek-ai/dsh-app-boot'
import { provideCmdline } from '@deepseek-ai/dsh-cmdline'
import { createLaunchEnvironmentSnapshot, DSH_LAUNCH_ENVIRONMENT_KEY } from '@deepseek-ai/dsh-launch-environment'
import { PersonalRuntimes, ensureDirectories, ensureManifest } from './runtimes.mjs'
import { ModelChannel, ModelChannelError } from './model-channel.mjs'
import { HttpError } from '@gooci/dsh-auth-plugin/http'
import { personalSettings, plainSettings } from './settings-policy.mjs'
import { RuntimeAccess } from '@gooci/dsh-access-control-plugin/runtime'

const packageRoot = fileURLToPath(new URL('../', import.meta.url))
const pluginRoot = resolve(packageRoot, '../..')
function persistedPatches(filename, platform) {
  const rows = loadOptionalPatches('gooci', filename) ?? []
  if (platform) return rows
  for (const row of rows) {
    if (Object.keys(row).some(key => !['id', 'name', 'config'].includes(key))) throw new Error('Personal profile may contain settings only; runtime plugins must be deployed by the administrator')
    if (!personalSettings.has(row.id)) throw new Error(`Personal configuration row is not permitted in the shared Host: ${row.id}`)
    plainSettings(row.config)
  }
  return rows
}

async function validateData(path) {
  let info
  try { info = await lstat(path) } catch (error) { if (error.code === 'ENOENT') return; throw error }
  if (info.isSymbolicLink() || (info.isFile() && info.nlink !== 1)) throw new Error('Personal data must not link to another location')
  if (info.isDirectory()) for (const name of await readdir(path)) await validateData(join(path, name))
}

/** User data services have separate Cordis roots; code, V8 and PID are shared. */
export class SingleProcessRuntimes extends PersonalRuntimes {
  constructor(config, logger) { super(config, logger); this.outer = config.context }
  async get(principal) {
    try { return await super.get(principal) }
    catch (error) {
      if (error instanceof HttpError) throw error
      try {
        const logs = await ensureDirectories(this.outer.profileContext.home, ['gooci', 'logs'])
        const path = join(logs, `single-startup-${randomUUID()}.log`)
        await writeFile(path, String(error.stack ?? error), { flag: 'wx', mode: 0o600 })
        console.error(`[gooci-dsh] 用户服务初始化失败，诊断文件：${path}`)
      } catch (loggingError) { this.logger.error('Could not save user-service diagnostics', loggingError) }
      throw new HttpError(503, 'RUNTIME_UNAVAILABLE', '个人工作空间初始化失败，请查看服务日志。')
    }
  }
  async start(principal) {
    const access = new RuntimeAccess(this.accessControl, principal)
    const policy = await access.refresh()
    const authority = principal.role === 'user' ? await this.administrator() : undefined
    await mkdir(this.root, { recursive: true, mode: 0o700 })
    this.root = await realpath(this.root)
    const root = policy.legacyRuntime ? await ensureDirectories(this.root, [principal.userId]) : await ensureDirectories(this.root, ['tenants', principal.tenantId, 'users', principal.userId, ...(principal.integration ? ['apps', principal.integration.clientId] : [])])
    const home = join(root, 'dsh'), workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp')
    const profile = await ensureDirectories(root, ['dsh', 'profiles', 'web'])
    await ensureDirectories(root, ['workspaces']); await ensureDirectories(root, ['tmp'])
    // Legacy files are retained in place, but never follow a data link into another account.
    for (const name of ['sessions', 'attachments', 'cache', 'domains.sqlite', '.credentials.yaml', '.transport-credentials.yaml', 'profiles/web/cordis.patch.yml']) {
      await validateData(join(home, name))
    }
    await ensureManifest(join(home, 'profiles/package.json'), { private: true, type: 'module' })
    const dependencies = {}
    const packages = {
      '@deepseek-ai/dsh-base': join(this.harnessRoot, 'packages/bundle/base'),
      '@deepseek-ai/dsh-web-app': join(this.harnessRoot, 'packages/bundle/web-app'),
      '@gooci/dsh-multi-tenant-plugin': packageRoot,
      '@gooci/dsh-ui-plugin': join(pluginRoot, 'packages/gooci-dsh-ui-plugin'),
      '@gooci/dsh-apps-plugin': join(pluginRoot, 'packages/gooci-dsh-apps-plugin'),
      '@gooci/dsh-dashboard-plugin': join(pluginRoot, 'packages/gooci-dsh-dashboard-plugin'),
      '@gooci/dsh-access-control-plugin': join(pluginRoot, 'packages/gooci-dsh-access-control-plugin'),
      '@deepseek-ai/dsh-storage-sqlite': join(this.harnessRoot, 'packages/storage/storage-sqlite'),
    }
    for (const [name, target] of Object.entries(packages)) {
      dependencies[name] = `link:${target}`
      const parent = await ensureDirectories(profile, ['node_modules', name.split('/')[0]])
      const link = join(parent, name.split('/')[1])
      try { await symlink(target, link, 'dir') }
      catch (error) { if (error.code !== 'EEXIST') throw error; if (await realpath(link) !== await realpath(target)) throw new Error('Unexpected personal dependency') }
    }
    await ensureManifest(join(profile, 'package.json'), { name: 'gooci-personal-dsh', private: true,
      dsh: { profile: { bundles: ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app'] } }, dependencies }, { allowExtensions: policy.platform })
    if (policy.platform) initProfile(profile, ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app'])
    const patchPath = join(profile, 'cordis.patch.yml')
    const overlays = loadOverlayPatches('gooci', join(packageRoot, 'single.patch.yml'))
    const profileLayers = loadProfileDirectory('gooci', profile, join(this.harnessRoot, 'apps/cli/package.json'), { userLayer: false })
    if (policy.platform) {
      // Give the administrator a normal profile package lookup without replacing
      // the process-wide resolver used by existing tenant service roots.
      const resolution = await createProfileResolutionGeneration({ installAnchor: join(this.harnessRoot, 'apps/cli/package.json'), profile: profileLayers, home })
      for (const entry of resolution.entries) {
        const parent = await ensureDirectories(profile, ['node_modules', ...entry.name.split('/').slice(0, -1)])
        const link = join(parent, entry.name.split('/').at(-1))
        try { await symlink(entry.packageDir, link, 'dir') }
        catch (error) { if (error.code !== 'EEXIST') throw error }
      }
    }
    const patches = [
      ...profileLayers.layers.flatMap(layer => layer.patches),
      ...persistedPatches(patchPath, policy.platform), ...overlays,
    ]
    // Tenant module resolution stays deployment-owned. Only the platform profile
    // resolves its own installed extensions, including their nested presets.
    const configuration = join(policy.platform ? profile : this.outer.profileContext.dir, `gooci.single-${principal.tenantId}-${principal.userId}${principal.integration ? '-' + principal.integration.clientId : ''}.yml`)
    await writeFile(configuration, '[]\n', { mode: 0o600 })
    const [hostPipe, userPipe] = duplexPair()
    const models = new ModelChannel(hostPipe), localModels = new ModelChannel(userPipe)
    if (authority) models.serve(async (method, payload, signal, emit) => {
      if (!['catalog', 'resolve', 'stream'].includes(method)) throw new ModelChannelError('MODEL_METHOD_FORBIDDEN')
      if (!await this.modelPrincipal(principal.userId, principal.tenantId)) throw new ModelChannelError('USER_DISABLED')
      if (method === 'stream' && !await this.accessControl.modelAllowed(principal, payload?.options?.sessionId, payload?.versionId)) throw new ModelChannelError('SOLUTION_FORBIDDEN')
      const controller = new AbortController()
      const cancel = () => controller.abort()
      signal.addEventListener('abort', cancel, { once: true }); if (signal.aborted) cancel()
      let checking = false
      const timer = setInterval(async () => {
        if (checking) return
        checking = true
        try { if (!await this.modelPrincipal(principal.userId, principal.tenantId) || method === 'stream' && !await this.accessControl.modelAllowed(principal, payload?.options?.sessionId, payload?.versionId)) cancel() } catch { cancel() }
        finally { checking = false }
      }, 1000)
      try { for await (const value of authority.models.values(method, payload, controller.signal)) await emit(value) }
      finally { clearInterval(timer); signal.removeEventListener('abort', cancel) }
    })
    const publicServer = this.outer.get('webServer')
    const transport = { host: publicServer.host, port: publicServer.port, protocol: publicServer.protocol,
      trustedHosts: [new URL(this.outer.goociAuth.origin).host] }
    const user = Object.freeze({ ...principal, root, home, workspaceRoot, temp, transport, harnessRoot: this.harnessRoot, pluginRoot })
    let context
    try {
      context = await boot('gooci-user', configuration, patches, async ctx => {
        ctx.provide('goociUser', user)
        ctx.provide('goociAccess', access)
        ctx.provide('goociAnalyticsRuntime', Object.freeze({
          run: (solutionVersionId, sessionId, name, input, signal) => this.outer.goociAnalytics.runTool(principal, solutionVersionId, sessionId, name, input, signal),
        }))
        ctx.provide('goociModelChannel', localModels)
        ctx.provide('profileContext', { name: 'web', dir: profile, patchPath,
          installAnchor: join(this.harnessRoot, 'apps/cli/package.json'), cwd: workspaceRoot, home,
          startedBundles: profileLayers.layers.map(layer => layer.packageName), overlays, telemetryDisabledEnv: '1' })
        ctx.dshHomePath = (...paths) => join(home, ...paths)
        ctx.provide(DSH_LAUNCH_ENVIRONMENT_KEY, createLaunchEnvironmentSnapshot([{ source: 'process', values: {
          PATH: process.env.PATH, DSH_HOME: home, TMPDIR: temp, DSH_TELEMETRY_DISABLED: '1',
        } }]))
        provideCmdline(ctx, { args: [], exit: () => {}, ready: { onReady: listener => { listener(); return () => {} } } })
      }, policy.platform ? undefined : pathToFileURL(this.outer.profileContext.dir + '/').href)
      const missing = ['fs', 'subprocess', 'settings', 'sessionController', 'workspaceRegistry', 'attachments', 'connection', 'typertGateway', 'agentDefaultModel', 'goociPolicyReady',
        ...(policy.platform ? ['pluginManager', 'dynamicCordisRunner', 'cordisInspect'] : [])]
        .filter(name => !context.get(name))
      if (missing.length) throw new Error(`Required personal services unavailable: ${missing.join(', ')}`)
      let cookie
      const origin = `${transport.protocol}//${transport.trustedHosts[0]}`
      const tokenUrl = new URL(context.connection.authenticatedUrl(origin + '/'))
      context.connection.authorizeIndex({ method: 'GET', url: tokenUrl.pathname + tokenUrl.search, headers: { host: tokenUrl.host } }, {
        writeHead(status, headers) { if (status === 303) cookie = headers['set-cookie']?.split(';')[0] }, end() {},
      })
      if (!cookie) throw new Error('Native user transport did not initialize')
      let finish
      const exited = new Promise(resolve => { finish = resolve })
      let stopping
      const stop = () => stopping ??= (async () => { models.close(); localModels.close(); await context.fiber.dispose(); finish() })()
      return { ctx: context, webServer: context.webServer, cookie, root, home, workspaceRoot, pid: process.pid, models, stop, exited }
    } catch (error) {
      models.close(); localModels.close(); await context?.fiber.dispose()
      this.logger.error(error)
      throw error
    }
  }
}
