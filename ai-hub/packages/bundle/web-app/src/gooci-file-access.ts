import { AsyncLocalStorage } from 'node:async_hooks'
import { lstat, realpath } from 'node:fs/promises'
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import type { Context } from '@deepseek-ai/cordis'
import type {} from '@deepseek-ai/dsh-api-session-controller'
import type {} from '@deepseek-ai/dsh-client-connection'
import type { ToolExecution } from '@deepseek-ai/dsh-tools'
import { goociEmployeeCookie } from './gooci-employee-route.ts'
import type { createGoociEmployeeSessions } from './gooci-employee-sessions.ts'
import { directoryForEmployees, personalWorkspace } from './gooci-personal-workspace.ts'
import type { createGoociPlants, PlantActor, PlantOptions } from './gooci-plant.ts'

const fileTools = new Set(['read', 'read_image', 'write', 'edit', 'str_replace_editor', 'glob', 'grep', 'present'])
const denied = '会话未绑定、员工授权已失效或文件不在授权工作区内'

function parts(root: string, target: string): string[] {
  const path = relative(root, target)
  if (isAbsolute(path) || path === '..' || path.startsWith(`..${sep}`)) throw new Error(denied)
  return path ? path.split(sep) : []
}

function targets(exec: ToolExecution): unknown[] {
  const args = exec.arguments as Record<string, unknown>
  switch (exec.name) {
    case 'present':
      if (!Array.isArray(args.files) || !args.files.length) throw new Error(denied)
      return args.files.map(file => file.path)
    case 'glob':
    case 'grep': return [args.path === undefined ? '.' : args.path]
    case 'str_replace_editor': return [args.path]
    default: return [args.file_path]
  }
}

/** Check each existing component, including links whose destination does not exist yet. */
async function checkTarget(cwd: string, target: unknown) {
  if (typeof target !== 'string' || !target.trim() || target.includes('\0') || target.split(/[\\/]/).includes('..')) {
    throw new Error(denied)
  }
  let current = cwd
  for (const part of parts(cwd, resolve(cwd, target))) {
    current = join(current, part)
    const stat = await lstat(current).catch((error: NodeJS.ErrnoException) => {
      if (error.code !== 'ENOENT') throw error
      return undefined
    })
    if (!stat) return
    if (stat.isSymbolicLink() || (!stat.isDirectory() && (!stat.isFile() || stat.nlink !== 1))) throw new Error(denied)
  }
}

/** Only the enterprise Web composition installs these listeners. A resumed session never acquires a new owner. */
export function registerGoociFileAccess(
  ctx: Context,
  sessions: ReturnType<typeof createGoociEmployeeSessions>,
  storage: string,
  projects: PlantOptions['projects'],
  developmentRoot?: ReturnType<typeof createGoociPlants>['developmentRoot'],
) {
  const requests = new AsyncLocalStorage<{ token: string | undefined }>()
  ctx.on('connection/rpc-scope', (headers, next) => requests.run({ token: goociEmployeeCookie(headers) }, next))

  async function verifyDirectory(cwd: string, actor: PlantActor, grant: Awaited<ReturnType<typeof projects>>) {
    const { enterpriseId } = grant
    if (!isAbsolute(cwd) || resolve(cwd) !== cwd || !enterpriseId.trim()) throw new Error(denied)
    if (dirname(cwd) === join(await realpath(storage), '.gooci-plants')) {
      const id = basename(cwd)
      const matches = grant.projects.filter(row => row.projectId === id)
      const binding = matches[0]
      if (!developmentRoot || !/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(id)
        || matches.length !== 1 || !binding || binding.authorId !== actor.userId) throw new Error(denied)
      // The live plant check must agree with the same enterprise lookup used to bind the Session.
      const root = await developmentRoot(id, { userId: actor.userId, deploymentId: actor.deploymentId })
      if (root.id !== id || root.appCode !== binding.appCode || root.sandboxRel !== `.gooci-plants/${id}`
        || root.workspacePath !== cwd || await realpath(cwd) !== cwd) throw new Error(denied)
      return
    }
    const workspace = await personalWorkspace(await directoryForEmployees(storage), { enterpriseId, userId: actor.userId })
    const root = await workspace.locate([])
    if (await workspace.locate(parts(root, cwd)) !== cwd) throw new Error(denied)
  }

  async function verifiedEmployee() {
    const token = requests.getStore()?.token
    const employee = sessions.identify(token)
    if (!employee) throw new Error(denied)
    const grant = await projects(employee)
    if (!grant.enterpriseId.trim() || !sessions.identify(token)) throw new Error(denied)
    return { token, employee, grant }
  }

  // The shared launch directory is a selector, never an employee's working directory.
  ctx.on('api-session/default-cwd', async (launch) => {
    if (launch !== storage) throw new Error(denied)
    const { token, employee, grant: { enterpriseId } } = await verifiedEmployee()
    const workspace = await personalWorkspace(await directoryForEmployees(storage), { enterpriseId, userId: employee.userId })
    const root = await workspace.locate([])
    if (!sessions.identify(token)) throw new Error(denied)
    return root
  })

  ctx.on('api-session/new-agent', async (cwd, next) => {
    const { token, employee, grant } = await verifiedEmployee()
    try {
      await verifyDirectory(cwd, employee, grant)
    } catch {
      throw new Error(denied)
    }
    if (!sessions.identify(token)) throw new Error(denied)
    const agent = await next()
    if (agent.session.header.cwd !== cwd) throw new Error(denied)
    sessions.bindWorkspace(agent.session, token, { ...employee, enterpriseId: grant.enterpriseId, workspaceId: cwd })
    return agent
  })

  function owner(exec: ToolExecution) {
    const session = exec.agent?.session
    const cwd = session?.header.cwd
    if (!session || !cwd) throw new Error(denied)
    const request = requests.getStore()
    return request ? sessions.authorizeWorkspace(session, cwd, request.token) : sessions.workspaceOwner(session, cwd)
  }

  ctx.on('tools/pre-execute', async (exec, next) => {
    if (!fileTools.has(exec.name)) return next()
    try {
      owner(exec)
    } catch {
      return { kind: 'deny' as const, reason: denied }
    }
    return next()
  })

  // Approval can suspend a call. Recheck the live grant and login at dispatch, not just before approval.
  ctx.on('tools/execute', async (exec, next) => {
    if (!fileTools.has(exec.name)) return next()
    try {
      const employee = owner(exec)
      const grant = await projects(employee)
      if (grant.enterpriseId !== employee.enterpriseId) throw new Error(denied)
      await verifyDirectory(employee.workspaceId, employee, grant)
      for (const path of targets(exec)) await checkTarget(employee.workspaceId, path)
      owner(exec)
    } catch {
      throw new Error(denied)
    }
    return next()
  })
}
