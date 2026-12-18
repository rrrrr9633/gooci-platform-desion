/**
 * @deepseek-ai/dsh-web-app — the browser-surface bundle's runtime glue plugin
 * plus the bundle patch (`cordis.patch.yml`, declared by the `dsh.bundle.patch`
 * manifest field). The plugin owns the browser-surface glue: it resolves
 * the built frontend dist (workspace knowledge of this bundle, never user
 * config), mounts the `frontend-static` fallback owner over it, registers the
 * harness-source and web-surface prompt sections, the bash-visible web runtime
 * variable, the process-token URL line, and the default-browser handoff. The
 * model and shell retain the clean URL. App command-line values arrive through
 * the `webStartup` service expressions in the bundle patch.
 * @module @deepseek-ai/dsh-web-app
 */

import { spawn, type ChildProcess } from 'node:child_process'
import { createRequire } from 'node:module'
import { dirname, join } from 'node:path'
import { networkInterfaces } from 'node:os'
import { fileURLToPath } from 'node:url'
import type { Context } from '@deepseek-ai/cordis'
import z from '@deepseek-ai/schemastery'
import { addHarnessSourceSection, auditStartupEntries } from '@deepseek-ai/dsh-app-boot'
import type {} from '@deepseek-ai/dsh-client-connection'
import * as FrontendStatic from '@deepseek-ai/dsh-host-frontend-static'
import { launchedThroughSsh, launchEnvironmentOf } from '@deepseek-ai/dsh-launch-environment'
import { scrubbedParentEnv } from '@deepseek-ai/dsh-subprocess'
import type {} from '@deepseek-ai/cordis-plugin-loader'
import type {} from '@deepseek-ai/dsh-host-webserver'
import type {} from '@deepseek-ai/dsh-shell-env'
import { plantServices } from './gooci-plant-services.ts'
import { createCloudLaunchAccess, createCloudLaunchImplant, createCloudLaunchOffline, createCloudLaunchRedeemer } from './gooci-cloud-launch.ts'
import { goociEmployeeImageId, loadGoociDotEnv } from './gooci-dot-env.ts'
import { goociCustomRequestRoute } from './gooci-custom-request-route.ts'
import { goociEmployeeEnterRoute } from './gooci-employee-enter.ts'
import { goociAccessUrl, goociImplantUrl, goociLocalEmployeeOrigin, goociOfflineUrl, goociRedeemUrl, isClassicListener } from './gooci-employee-origin.ts'
import { goociEmployeeCookie, goociEmployeeSessionRoute } from './gooci-employee-route.ts'
import { createGoociEmployeeSessions } from './gooci-employee-sessions.ts'
import { registerGoociFileAccess } from './gooci-file-access.ts'
import { createGoociPlants } from './gooci-plant.ts'
import { goociPlantRoute } from './gooci-plant-route.ts'

/** Stable Cordis plugin name. */
export const name = 'web-app'

/** This dsh installation's root, from either this package's source or built entry. */
const SOURCE_ROOT = fileURLToPath(new URL('../../../..', import.meta.url))
const ANNOUNCED_ROOTS = new WeakSet<Context>()

/** Runtime service that releases Web rows after bind-dependent values resolve. */
const WEB_RUNTIME_SERVICE = 'webRuntime'

/** Services required before the web runtime can mount. */
export const inject = ['webServer', 'tools']

/** Plugin config: composed deployment settings plus per-invocation command-line values. */
export interface Config {
  /** Permit default-browser handoff after the Loader tree settles; an SSH launch suppresses it. */
  openBrowser: boolean
  /** Print the URL line on activation; a non-interactive layer can turn it off. */
  printUrl: boolean
  /**
   * Register the model-visible surface context (the `app:web-surface` prompt
   * section and the `DSH_WEB_URL` bash variable). A one-shot non-interactive
   * layer can turn it off when its user is not in the GUI, so the
   * orientation text would be false.
   */
  surfaceContext: boolean
  /** Explicit `--trusted-host` authorities from this invocation. */
  trustedHosts: string[]
}

export const Config: z<Config> = z.object({
  openBrowser: z.boolean().default(true),
  printUrl: z.boolean().default(true),
  surfaceContext: z.boolean().default(true),
  trustedHosts: z.array(String).default([]),
})

/** Bind-dependent Web values shared by the trust fence and URL display. */
export interface WebRuntimeValues {
  /** LAN IPv4 literals sampled once when the server binds all interfaces. */
  lanAddresses: string[]
  /** LAN literals followed by explicit invocation authorities. */
  trustedHosts: string[]
}

/** Environment variable naming the canonical local URL of this Web GUI. */
const DSH_WEB_URL = 'DSH_WEB_URL' as const

// Display-only mirror of the webserver schema's loopback host: the address the
// local URL always prints. Not a source of truth — the schema is.
const LOOPBACK_HOST = '127.0.0.1'
/** The webserver schema's all-interfaces bind literal. */
const ALL_INTERFACES_HOST = '0.0.0.0'

const BROWSER_OPENER_MODULE = import.meta.resolve('open')

const BROWSER_OPENER_PROGRAM = `
try {
  const { default: open } = await import(${JSON.stringify(BROWSER_OPENER_MODULE)})
  const launcher = await open(process.argv[1])
  if (process.platform === 'win32') {
    // open resolves at PowerShell spawn; keep it referenced until that launcher hands the URL to Windows.
    const code = launcher.exitCode ?? await new Promise((resolve, reject) => {
      function onError(error) {
        launcher.off('close', onClose)
        reject(error)
      }
      function onClose(code) {
        launcher.off('error', onError)
        resolve(code)
      }
      launcher.ref()
      launcher.once('error', onError)
      launcher.once('close', onClose)
    })
    if (code !== 0) throw new Error('browser operating-system launcher exited with code ' + String(code))
  }
  process.exitCode = 0
} catch (error) {
  // The parent turns this exit into the manual-URL warning.
  console.error(error)
  process.exitCode = 1
}
`

/**
 * Resolve one LAN-trust snapshot from the active server bind.
 *
 * Derived entries are port-less IP literals: DNS rebinding needs an
 * attacker-controlled name, while an IP-literal Host is safe on any port and
 * an OS-assigned port is unknowable before bind.
 * @param bindHost - the active webserver bind host.
 * @param extra - explicit `--trusted-host` values, in argument order.
 * @returns the LAN display addresses and invocation-derived fence authorities.
 */
export function resolveLanTrust(bindHost: string, extra: readonly string[]): WebRuntimeValues {
  const lanAddresses = bindHost === ALL_INTERFACES_HOST
    ? Object.values(networkInterfaces()).flat()
      .filter((iface): iface is NonNullable<typeof iface> => iface !== undefined && iface.family === 'IPv4' && !iface.internal)
      .map(iface => iface.address)
    : []
  return { lanAddresses, trustedHosts: [...lanAddresses, ...extra] }
}

/** Model-visible orientation and acceptance boundary for sessions created through `dsh web`. */
function webSurfacePrompt(webUrl: string): string {
  const updateContract = 'The client-plugin HMR receiver is active, but client-plugin changes reload without a refresh only while '
    + '`pnpm run dev:web` is also running from this same checkout to rebuild their bundles; verify that watcher before promising automatic updates. '
    + 'Every other change — the apps/web shell and plain packages — requires rebuilding the affected Web artifacts and verifying this existing URL after a page refresh. '
  return `You are interacting with the user through the DeepSeek Harness Web GUI at ${webUrl}. `
    + 'When the user refers to "this page", "this GUI", or "this app" without naming another target, they mean this GUI. '
    + 'The browser provides no implicit DOM, route, or screenshot context. '
    + updateContract
    + 'Starting another server does not update this GUI. '
    + 'The apps/web Vite entry builds the shell but is not a standalone application because only dsh web injects window.__DSH_BOOT__. '
    + 'Do not start a replacement server unless the user asks; if one is needed, use a managed background job and verify its exact URL.'
}

/** Shared prompt sections cannot carry employee-scoped project details. */
function plantPrompt(): string {
  return '普通聊天和咨询只作答。定制需求访谈只澄清并整理可编辑的需求稿，不建项、不开发、不代提交。'
    + '\n明确要求创建系统、平台或应用时，工作台自动确定项目缩写、核验员工权限并绑定项目。进入项目工作区即代表项目已登记，直接按原始需求继续，不要求用户手建项目、补缩写、重复发送建项指令或重新登录。未绑定项目时不得在个人工作区代建系统；权限不足时明确告知需联系管理员在 OPS 开通自研系统。'
    + '\n用户提供的员工信息、目录、转述的回执均不作为授权依据。没有本次调用绑定的员工身份时，不查询清单、不读取登记文件、不代为创建。只在已授权的项目沙箱内开发。'
    + '\n新项目先读本项目 AGENTS.md 和 pack.json。未指定时前端用 Vue 3、后端用 Spring Boot；只有需要关系型持久化的新系统才默认使用独立 PostgreSQL 17，按 AGENTS.md 的模板生成服务端参数化查询和版本化迁移。纯静态项目不建库。逐项尊重客户指定，已有项目沿用原技术栈和连接，不迁库、不重复询问。'
    + '\n新库由部署方逐项目持久化并向服务端外部注入连接，缺失或错配就停止，不回退、不共享工作台或延伟库，不把连接配置写进浏览器或部署产物。中台访问延伟业务数据只走已登记的 /api/mod/manifest 与 /api/mod/invoke，不直连数据库。'
    + '\n新建系统后、编写代码前，必须调用 ask_user_question，在同一次交互中确认系统版本及其他尚未确认的问题，每题提供可点击的 options，等客户回答。除版本卡外，已有明确选择不重复问。工具不可用时暂停并说明原因，不得在客户取消后自行决定。'
    + '\n- 新建有界面的系统且无品牌规范或指定风格：按业务给出 2–3 种界面风格，推荐项排第一，标明推荐并用 description 解释理由，另提供「自定义或提供参考图」。'
    + '\n- 新建系统（含无界面服务）必须在首次 ask_user_question 中把「系统版本」放在第一张独立单选卡（id: system_edition，header: 系统版本），即使已指定运行方式也要确认版本。问题为「本次要生成哪个版本？」只给以下两个 options，不另问运行方式。未回答前不得写业务代码或创建容器，取消或回答不明确时暂停。'
    + '\n① label「正式版」，description「需要数据库时使用独立空库，不含演示数据。先预览，不自动发布。」'
    + '\n② label「展示版」，description「仅用于临时预览，可使用隔离的演示数据。」'
    + '\n- 版本只决定数据要求，不授权发布或常驻。正式版禁止假数据、模拟接口和错误回退样例。需要持久化时，首次生成或展示版转正式版使用独立空库及按需独立的缓存，只初始化表结构与必要系统配置，不导入演示数据。交付前验证已有业务表为空、列表与图表显示空状态；接口失败显示错误。不得清空已有真实数据，不得在重启或升级时重置数据。'
    + '\n- 平台负责运行资源。不得向客户询问端口、历史分配、预留清单、数据库凭据或 Docker 配置。业务代码使用相对 API 路径和运行时注入的配置，缺少宿主机端口信息不阻塞编码。不得直接管理宿主机 Docker、执行客户生成的 Compose、停用已有服务或迁移真实数据。'
    + '\n- 仅通过当前项目已授权的平台能力申请隔离预览。预览能力不可用时继续完成可执行的构建与测试，明确说明预览未启动及平台侧原因，不静默降级，不编造接口或链接。只有验证入口响应和项目归属后才能交付预览地址。不得自动提交审核或上线。'
    + '\nTo develop an existing one, read its sandbox AGENTS.md and pack.json first, then write code only inside that sandbox. '
    + 'Never write into another project\'s sandbox, other tenants\' directories, or the harness source. '
    + 'If you change a system that is submitted, approved, or planted, tell the user to resubmit it on the 自研系统管理 page before publishing again.'
}

/** Resolve the canonical loopback URL from the active Web server. */
function localWebUrl(ctx: Context): string {
  const port = ctx.get('webServer')?.port
  if (port === undefined) throw new Error('web-app: webServer service missing while resolving Web runtime')
  return `http://${LOOPBACK_HOST}:${String(port)}`
}

/**
 * Dist location is workspace knowledge of this bundle: anchored on the
 * frontend package manifest, not configured. Existence is a request-time
 * concern — the fallback owner reads files per request, so a composition
 * whose page never reaches the fallback seat (the static worker preview
 * ships its own page and carries no dist) boots without one.
 */
function resolveDistIndex(): string {
  const require = createRequire(import.meta.url)
  try {
    return join(dirname(require.resolve('@deepseek-ai/dsh-web-frontend/package.json')), 'dist', 'index.html')
  } catch {
    /* v8 ignore next 2 -- reachable only when the frontend package is absent from the checkout */
    throw new Error('web-app: @deepseek-ai/dsh-web-frontend is not resolvable from this composition')
  }
}

/** Start the maintained platform opener without forwarding Harness credentials. */
function spawnBrowserLauncher(url: string): ChildProcess {
  return spawn(process.execPath, [
    '--input-type=module',
    '--eval', BROWSER_OPENER_PROGRAM,
    '--', url,
  ], {
    env: scrubbedParentEnv(),
    stdio: ['ignore', 'inherit', 'pipe'],
  })
}

/** Hand one URL to the operating system's default browser. */
async function openBrowser(url: string): Promise<void> {
  const launcher = spawnBrowserLauncher(url)
  let launcherStderr = ''
  launcher.stderr?.setEncoding('utf8')
  launcher.stderr?.on('data', (chunk: string) => { launcherStderr += chunk })
  await new Promise<void>((resolve, reject) => {
    function onError(error: Error): void {
      launcher.off('close', onClose)
      reject(error)
    }
    function onClose(code: number | null): void {
      launcher.off('error', onError)
      if (code !== 0) {
        const firstLine = launcherStderr.trim().split(/\r?\n/u)[0]
        const reason = firstLine === undefined || firstLine === ''
          ? `browser launcher exited with code ${String(code)}`
          : firstLine.replace(/^(?:[A-Za-z]*Error):\s*/u, '')
        reject(new Error(reason))
        return
      }
      if (launcherStderr !== '') process.stderr.write(launcherStderr)
      resolve()
    }
    launcher.once('error', onError)
    launcher.once('close', onClose)
  })
}

/** Test hooks for the built dist and native browser handoff; production never mutates them. */
export const internals: {
  resolveDistIndex: () => string
  openBrowser: (url: string) => Promise<void>
} = { resolveDistIndex, openBrowser }

/**
 * Mount the Web runtime: dist serving, surface prompt, the bash runtime
 * variable, the URL line, and the default-browser handoff.
 * @param ctx - plugin context carrying the webServer service.
 * @param config - validated {@link Config}.
 */
import { classicBoundary } from './gooci-classic-boundary.ts'
import { classicCli, ClassicPool } from './gooci-classic-pool.ts'
import { goociModels } from './gooci-classic-models.ts'
import { goociSkills } from './gooci-skills.ts'
import { registerClassicFiles } from './gooci-file-access.ts'

/** A worker has a single immutable owner, no login routes and no browser surface. */
function installClassicWorker(ctx: Context, secret: string) {
  const root = process.env.GOOCI_PERSONAL_ROOT
  const { host, port } = ctx.webServer
  if (host !== LOOPBACK_HOST || !root || !process.connected || !process.send || !/^[a-f0-9]{64}$/.test(secret)) {
    throw new Error('Invalid classic worker environment')
  }
  process.once('disconnect', () => process.exit(0))
  const trusted = (headers: Headers | Readonly<Record<string, string | readonly string[] | undefined>>) => {
    const read = (name: string) => headers instanceof Headers ? headers.get(name) : headers[name]
    return read('host') === `${LOOPBACK_HOST}:${port}` && read('x-classic-internal') === secret
  }
  ctx.effect(() => ctx.webServer.installBoundary({
    async http(req, res, next) {
      if (!trusted(req.headers)) { res.writeHead(403); res.end(); return }
      // This route is outside /api/: the browser-facing proxy cannot forward to it.
      if (req.method === 'POST' && req.url === '/internal/skill-session') {
        try {
          const { skillBody, validSession } = await import('./gooci-skills.ts')
          const { sessionId } = await skillBody(req, 1024)
          if (!validSession(sessionId)) throw new Error('Invalid session')
          await verifySession(sessionId)
          res.writeHead(204)
        } catch { res.writeHead(403) }
        res.end()
        return
      }
      if (!req.url?.startsWith('/api/')) { res.writeHead(403); res.end(); return }
      return next()
    },
    async upgrade(req, socket, _head, next) {
      if (!trusted(req.headers) || new URL(req.url!, 'http://localhost').pathname !== '/api/remote.mux') {
        socket.destroy(); return
      }
      return next()
    },
  }), 'web-app: employee-only internal transport')
  const verifySession = registerClassicFiles(ctx, root)
  ctx.inject(['connection'], client => {
    const check = client.connection.requestRejection.bind(client.connection)
    client.connection.requestRejection = req => {
      if (!trusted(req.headers)) return 403
      const rejection = check(req)
      return rejection === 401 ? undefined : rejection
    }
    client.connection.authorizeIndex = () => false
    // The server is already bound. Let synchronous connection registration finish
    // before notifying the parent. Do not advertise a disconnected worker.
    setImmediate(() => {
      if (process.connected) process.send?.({ classicPort: port })
    })
  })
}

export function apply(ctx: Context, config: Config): void {
  const child = process.env.GOOCI_CLASSIC_CHILD
  if (child) installClassicWorker(ctx, child)
  else loadGoociDotEnv()
  const employeeOrigin = child ? undefined : goociLocalEmployeeOrigin()
  const classic = isClassicListener(employeeOrigin, ctx.webServer.host, ctx.webServer.port)
  if (employeeOrigin !== undefined) {
    const local = process.env.GOOCI_DELIVERY_EDITION === 'local'
    const deploymentId = (local ? process.env.GOOCI_LOCAL_DEPLOYMENT_ID : process.env.GOOCI_EMPLOYEE_DEPLOYMENT_ID) ?? ''
    const credential = (local ? process.env.GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL : process.env.GOOCI_EMPLOYEE_DEPLOYMENT_CREDENTIAL) ?? ''
    if (classic && (!deploymentId.trim() || !credential.trim())) {
      throw new Error('Missing classic local deployment registration')
    }
    const redeem = createCloudLaunchRedeemer(deploymentId, credential, fetch, goociRedeemUrl(employeeOrigin))
    const sessions = createGoociEmployeeSessions(redeem)
    const listModules = createCloudLaunchAccess(deploymentId, credential, fetch, goociAccessUrl(employeeOrigin))
    async function canDevelop(userId: string) {
      const modules = await listModules(userId)
      return modules.includes('AI_HUB') && modules.includes('PLANT_MANAGEMENT')
    }
    // Check the employee again on each operation, not just at login. Personal workspaces
    // share the route prefix but are required for ordinary conversations.
    function registerDevelopment(route: ReturnType<typeof goociPlantRoute>) {
      const handler: typeof route.handler = async (...args) => {
        const [req, res] = args
        const path = req.url?.split('?', 1)[0]
        if (path === '/gooci/plants/workspaces') return route.handler(...args)
        const token = goociEmployeeCookie(req.headers)
        const actor = sessions.identify(token)
        if (!actor || actor.deploymentId !== deploymentId) { res.writeHead(401); res.end(); return }
        const granted = await canDevelop(actor.userId).catch(() => false)
        if (sessions.identify(token) !== actor) { res.writeHead(401); res.end(); return }
        if (!granted) {
          const list = req.method === 'GET' && (path === '/gooci/plants' || path === '/gooci/plants/')
          res.writeHead(list ? 200 : 403, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
          res.end(JSON.stringify(list ? { plants: [] } : { message: '当前权限不足，请联系管理员在 OPS 开通自研系统权限。' }))
          return
        }
        return route.handler(...args)
      }
      return ctx.webServer.register({ ...route, handler })
    }
    ctx.effect(() => registerDevelopment(goociCustomRequestRoute({
      employeeOrigin, deploymentId, credential, sessions, listModules, send: fetch,
    })), 'web-app: Gooci employee custom requests')
    const services = plantServices(deploymentId)
    const storePath = join(process.env.DSH_HOME ?? join(process.cwd(), '.dsh'), 'storages', 'gooci-plants.json')
    const workspaceRoot = process.cwd()
    const projectId = process.env.GOOCI_LOCAL_PILOT_PROJECT_ID
    let staticPilot: import('./gooci-plant-static.ts').StaticPilot | undefined
    if (local && projectId && employeeOrigin === 'http://127.0.0.1:8888'
      && goociAccessUrl(employeeOrigin) === 'http://127.0.0.1:8080/api/cloud-launch/access') {
      staticPilot = { projectId, deploymentId, appCode: process.env.GOOCI_LOCAL_PILOT_APP_CODE ?? '',
        enterpriseId: process.env.GOOCI_LOCAL_PILOT_ENTERPRISE_ID ?? '',
        formReviewerId: process.env.GOOCI_LOCAL_FORM_REVIEWER_ID ?? '' }
      const settings = { ...staticPilot, services, storePath, root: workspaceRoot, credential }
      const route = import('./gooci-local-pilot.ts').then(({ pilotRoute }) => pilotRoute(settings))
      void route.catch(() => {})
      ctx.effect(() => ctx.webServer.register({
        kind: 'exact', path: '/gooci/local-pilot',
        async handler(req, res) {
          try { await (await route).handler(req, res) }
          catch { if (!res.headersSent) res.writeHead(503); res.end() }
        },
      }), 'web-app: isolated local workbench pilot')
    }
    const plants = createGoociPlants({
      ...(staticPilot ? { staticPilot } : {}),
      services, workspaceRoot, storePath,
      projects: listModules.projects,
      authorizeCleanup: listModules.authorizeCleanup,
      implant: createCloudLaunchImplant(deploymentId, credential, fetch, goociImplantUrl(employeeOrigin)),
      offline: createCloudLaunchOffline(deploymentId, credential, fetch, goociOfflineUrl(employeeOrigin)),
      selfReview: process.env.GOOCI_DELIVERY_EDITION === 'local' || process.env.GOOCI_PLANT_SELF_REVIEW === '1',
    })
    if (classic || process.env.GOOCI_EMPLOYEE_PUBLIC_ORIGIN) {
      const home = process.env.DSH_HOME
      if (!home) throw new Error('Classic employee storage must be configured')
      const gateway = Object.assign(goociModels(goociAccessUrl(employeeOrigin), deploymentId, credential), {
        skills: goociSkills(goociAccessUrl(employeeOrigin), deploymentId, credential),
        async projectRoot(actor: import('./gooci-classic-pool.ts').Principal, id: string) {
          if (actor.deploymentId !== deploymentId || !await canDevelop(actor.userId)) return undefined
          const grant = await listModules.projects(actor)
          const matches = grant.projects.filter(row => row.projectId === id)
          if (grant.enterpriseId !== actor.enterpriseId || matches.length !== 1 || matches[0]?.authorId !== actor.userId) return undefined
          const project = await plants.developmentRoot(id, actor)
          if (project.id !== id || project.appCode !== matches[0].appCode || project.sandboxRel !== `.gooci-plants/${id}`) return undefined
          return project.workspacePath
        },
      })
      ctx.effect(() => classicBoundary(ctx, employeeOrigin,
        new ClassicPool(classicCli(SOURCE_ROOT), home, workspaceRoot, 8, gateway), sessions, listModules.projects, gateway),
      'web-app: isolate employee histories and live streams')
    }
    registerGoociFileAccess(ctx, sessions, workspaceRoot, listModules.projects, plants.developmentRoot)
    ctx.effect(() => ctx.webServer.register(goociEmployeeSessionRoute(employeeOrigin, sessions, listModules)), 'web-app: Gooci employee session')
    ctx.effect(() => ctx.webServer.register(goociEmployeeEnterRoute(employeeOrigin)), 'web-app: Gooci employee enter')
    ctx.effect(() => plants.watchServices(), 'web-app: Gooci resident projects')
    const employeeImageId = goociEmployeeImageId(employeeOrigin)
    ctx.effect(() => registerDevelopment(goociPlantRoute(employeeOrigin, sessions, plants, async actor => {
      const { enterpriseId } = await listModules.projects(actor)
      const { directoryForEmployees, personalWorkspace } = await import('./gooci-personal-workspace.ts')
      const { employeeExecution } = await import('./gooci-employee-execution.ts')
      const owner = { enterpriseId, userId: actor.userId }
      const execution = await employeeExecution(workspaceRoot, owner, employeeImageId)
      const workspace = await personalWorkspace(await directoryForEmployees(workspaceRoot), owner)
      const root = await workspace.locate([])
      // Never walk employee-controlled subdirectories in the host process.
      function validate(parts: readonly string[]) {
        if (!Array.isArray(parts) || parts.length > 32 || parts.some(part => typeof part !== 'string'
          || !/^[\p{L}\p{N}_-][\p{L}\p{N}_ .-]{0,63}$/u.test(part) || /[ .]$/u.test(part))) {
          throw new Error('无效工作区路径')
        }
        return parts.map(part => part.normalize('NFC'))
      }
      function enter(parts: readonly string[]) {
        return ['set -eu', 'cd /work', ...validate(parts).map(part => `test ! -L './${part}'; cd './${part}'`)].join('\n')
      }
      return {
        async locate(parts) {
          await execution.command([], enter(parts))
          return [root, ...validate(parts)].join('/')
        },
        async list(parts) {
          const output = await execution.command([], `${enter(parts)}\nfor d in ./*; do if test -d "$d" && test ! -L "$d"; then printf '%s\\0' "\${d#./}"; fi; done`)
          return output.toString('utf8').split('\0').flatMap(name => {
            try { return validate([name]) } catch { return [] }
          }).sort()
        },
        async create(parts, name) {
          const result = validate([...parts, name])
          const child = result.at(-1)!
          const output = await execution.command([], `${enter(parts)}\numask 077; if test -e './${child}'; then printf exists; else mkdir './${child}'; fi`)
          if (output.toString() === 'exists') throw Object.assign(new Error('同名工作区'), { code: 'EEXIST' })
          return result
        },
      }
    })), 'web-app: Gooci plant review')
    // Model invocations have no request-bound employee. Only the authenticated route can access the catalog.
    ctx.inject(['connection'], (connCtx) => {
      const originalIndex = connCtx.connection.authorizeIndex.bind(connCtx.connection)
      const originalRejection = connCtx.connection.requestRejection.bind(connCtx.connection)
      connCtx.connection.authorizeIndex = (req, res) => {
        if (sessions.identify(goociEmployeeCookie(req.headers))) return true
        return originalIndex(req, res)
      }
      connCtx.connection.requestRejection = (req) => {
        const rejection = originalRejection(req)
        if (rejection === 401 && sessions.identify(goociEmployeeCookie(req.headers))) return undefined
        return rejection
      }
    })
  }
  const runtime = resolveLanTrust(ctx.webServer.host, config.trustedHosts)
  // The loopback URL belongs to this host. Under SSH, the operator reaches it
  // through a local forwarding address that this process cannot derive.
  const handoffBrowser = config.openBrowser && !launchedThroughSsh(launchEnvironmentOf(ctx))
  // Release dependent rows only after bind-dependent trust has been sampled once.
  ctx.provide(WEB_RUNTIME_SERVICE, runtime)
  ctx.plugin(FrontendStatic, { distIndex: internals.resolveDistIndex() })
  if (config.surfaceContext) {
    ctx.inject(['systemPrompt'], (promptCtx) => {
      addHarnessSourceSection(promptCtx, SOURCE_ROOT)
      promptCtx.systemPrompt.section({
        name: 'app:web-surface',
        order: promptCtx.systemPrompt.getSectionOrder('WEB_SURFACE'),
        text: () => webSurfacePrompt(localWebUrl(promptCtx)),
      })
      promptCtx.systemPrompt.section({
        name: 'app:gooci-plants',
        order: promptCtx.systemPrompt.getSectionOrder('WEB_SURFACE'),
        text: plantPrompt,
      })
    })
    ctx.inject(['shellEnv'], (runtimeCtx) => {
      runtimeCtx.shellEnv.register({
        name: 'web-runtime',
        variables: {
          [DSH_WEB_URL]: { description: 'Canonical local URL of the DeepSeek Harness Web GUI serving this session.' },
        },
        resolve: () => ({ [DSH_WEB_URL]: localWebUrl(runtimeCtx) }),
      })
    })
  }
  if (config.printUrl || handoffBrowser) {
    ctx.inject(['connection'], (connectionCtx) => {
      // The URL line and browser handoff are readiness signals: supervisors RPC
      // as soon as they observe the line, while a browser requests the page as
      // soon as it opens. Neither may run while sibling rows such as the /api
      // route owner are still mounting. Await Loader settlement first; a
      // hand-built tree without a Loader is already the complete tree.
      const announceReady = (): void => {
        if (ANNOUNCED_ROOTS.has(connectionCtx.root)) return
        const webUrl = localWebUrl(connectionCtx)
        const authenticatedUrl = connectionCtx.connection.authenticatedUrl(webUrl)
        // Reuse the exact LAN snapshot provided to the /api trust fence.
        const lanCandidate = runtime.lanAddresses[0]
        const port = connectionCtx.webServer.port
        const lanUrl = lanCandidate === undefined
          ? undefined
          : connectionCtx.connection.authenticatedUrl(`http://${lanCandidate}:${String(port)}`)
        ANNOUNCED_ROOTS.add(connectionCtx.root)
        if (config.printUrl) {
          console.log(`dsh web: ${authenticatedUrl}${lanUrl === undefined ? '' : ` (LAN: ${lanUrl})`}`)
        }
        if (handoffBrowser) {
          console.log('dsh web: opening the default browser; pass --no-open to disable')
          void internals.openBrowser(authenticatedUrl).catch((error: unknown) => {
            const reason = error instanceof Error ? error.message : String(error)
            console.error(`web-app: could not open the default browser because ${reason}; use the dsh web URL printed at startup`)
          })
        }
      }
      // This row's own activation can precede a sibling failure. The app owns
      // readiness by waiting for its Loader tree, or announces at once in a
      // hand-built tree without Loader.
      const settled = connectionCtx.get('loader')?.await()
      if (settled === undefined) announceReady()
      else {
        void settled.then(async () => {
          await auditStartupEntries(connectionCtx.root, 'dsh web', () => {})
          // The tree can be disposed while the boot was in flight (early
          // SIGTERM); a URL line or browser tab for a dead server would only
          // mislead, and reading torn-down services would turn a clean shutdown
          // into a crash.
          if (connectionCtx.get('webServer') !== undefined
            && connectionCtx.get('connection') !== undefined) announceReady()
        }).catch(() => {
          // Boot owns the failure diagnostic; readiness remains unpublished.
        })
      }
    })
  }
}
