import { createHash, randomBytes } from 'node:crypto'
import { modelBridge, type ModelGateway } from './gooci-classic-models.ts'
import { fork } from 'node:child_process'
import { join } from 'node:path'
import { directoryForEmployees, personalWorkspace, type WorkspaceOwner } from './gooci-personal-workspace.ts'

export interface Principal extends WorkspaceOwner { deploymentId: string }
export function principalKey(actor: Principal) {
  const ids = [actor.deploymentId, actor.enterpriseId, actor.userId]
  if (!ids.every(id => typeof id === 'string' && id.trim())) throw new Error('Employee required')
  return createHash('sha256').update(JSON.stringify(ids)).digest('hex')
}

export interface Channel { port: number; secret: string }
interface Entry {
  ready: Promise<Channel>
  stop: () => void
  leases: number
  touched: number
  closing: boolean
}

/** Exactly one writer per deployment/enterprise/employee on a single classic host. */
export class ClassicPool {
  private readonly entries = new Map<string, Entry>()
  private readonly timer = setInterval(() => this.reap(), 60_000).unref()
  private closed = false

  constructor(private cli: string, private home: string, private storage: string, private limit = 8,
    private gateway: ModelGateway = async () => new Response(null, { status: 403 })) {}

  async acquire(actor: Principal) {
    const key = principalKey(actor)
    let entry = this.entries.get(key)
    if (this.closed || entry?.closing) throw new Error('Unavailable')
    if (!entry) {
      if (this.entries.size >= this.limit) throw new Error('Busy')
      const fresh: Entry = { ready: this.launch(actor, key), leases: 0, touched: Date.now(), closing: false, stop() {} }
      this.entries.set(key, fresh)
      void fresh.ready.catch(() => {
        if (this.entries.get(key) === fresh) {
          fresh.closing = true
          fresh.stop()
        }
      })
      entry = fresh
    }
    entry.leases++
    let released = false
    const release = () => {
      if (released) return
      released = true
      entry.leases--
      entry.touched = Date.now()
    }
    try { return { channel: await entry.ready, release } }
    catch (error) { release(); throw error }
  }

  private async launch(actor: Principal, key: string): Promise<Channel> {
    await Promise.resolve()
    const entry = this.entries.get(key)!
    let spawned = false
    let bridge: Awaited<ReturnType<typeof modelBridge>> | undefined
    try {
      // Separate from both the legacy shared home and employee-editable workspaces.
      const state = await personalWorkspace(await directoryForEmployees(this.home), {
        enterpriseId: 'classic-v1', userId: key,
      })
      const home = await state.locate([])
      const work = await personalWorkspace(await directoryForEmployees(this.storage), actor)
      const root = await work.locate([])
      if (this.closed || entry.closing) throw new Error('Closed')
      const secret = randomBytes(32).toString('hex')
      const env: NodeJS.ProcessEnv = {
        PATH: process.env.PATH, HOME: home, DSH_HOME: home, DSH_TELEMETRY_DISABLED: '1',
        GOOCI_CLASSIC_CHILD: secret, GOOCI_PERSONAL_ROOT: root,
      }
      // No deployment credentials, provider keys, shared configuration or personal overrides.
      const { writeFile } = await import('node:fs/promises')
      const { constants } = await import('node:fs')
      const patches = [
        { id: 'session-query-sqlite', config: { path: ':memory:', openAt: 'first-search' } },
      ]
      const patch = join(home, 'classic-query.cordis.yml')
      await writeFile(patch, JSON.stringify(patches) + '\n', {
        flag: constants.O_WRONLY | constants.O_CREAT | constants.O_TRUNC | constants.O_NOFOLLOW, mode: 0o600,
      })
      bridge = await modelBridge({ deploymentId: actor.deploymentId, enterpriseId: actor.enterpriseId, userId: actor.userId }, this.gateway)
      Object.assign(env, bridge.env)
      if (this.closed || entry.closing) throw new Error('Closed')
      const child = fork(this.cli, ['--profile', 'web', '--patch', patch, '--host', '127.0.0.1', '--port', '0', '--no-open'], {
        cwd: this.storage, env, execArgv: [], stdio: ['ignore', 'ignore', 'ignore', 'ipc'],
      })
      spawned = true
      child.once('exit', bridge.close)
      child.once('error', bridge.close)
      entry.stop = () => {
        bridge?.close()
        child.kill('SIGTERM')
        setTimeout(() => { if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL') }, 10_000).unref()
      }
      return await new Promise<Channel>((resolve, reject) => {
        const fail = () => {
          clearTimeout(timer)
          reject(new Error('Employee runtime unavailable'))
        }
        const timer = setTimeout(fail, 45_000)
        child.once('error', () => {
          if (!child.pid && this.entries.get(key) === entry) this.entries.delete(key)
          fail()
        })
        child.once('exit', () => {
          if (this.entries.get(key) === entry) this.entries.delete(key)
          fail()
        })
        child.on('message', (message: unknown) => {
          if (!message || typeof message !== 'object' || !('classicPort' in message)) return
          const port = message.classicPort
          if (typeof port !== 'number' || !Number.isInteger(port) || port < 1 || port > 65535 || entry.closing) return fail()
          clearTimeout(timer)
          resolve({ port, secret })
        })
      })
    } finally {
      if (!spawned) bridge?.close()
      if (!spawned && this.entries.get(key) === entry) this.entries.delete(key)
    }
  }

  private reap() {
    for (const entry of this.entries.values()) {
      if (entry.closing || entry.leases || Date.now() - entry.touched < 30 * 60_000) continue
      entry.closing = true
      entry.stop()
    }
  }

  close() {
    this.closed = true
    clearInterval(this.timer)
    for (const entry of this.entries.values()) {
      if (!entry.closing) entry.stop()
      entry.closing = true
    }
  }
}

export function classicCli(root: string) { return join(root, 'apps', 'cli', 'lib', 'bin.js') }
