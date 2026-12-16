import { Service } from '@deepseek-ai/cordis'
import { LocalSubprocessRuntime } from '@deepseek-ai/dsh-subprocess-local'
import { confinedCommand } from './confinement.mjs'
import { confinedPath } from './personal-fs.mjs'
import { createLinuxToolSandbox } from './linux-tool-sandbox.mjs'

/** Only tool processes are spawned; no per-user DSH or Node worker is created. */
export default class PersonalSubprocess extends LocalSubprocessRuntime {
  constructor(ctx) { super(ctx); this.user = ctx.goociUser }
  async [Service.init]() {
    if (this.user.integration) return
    if (process.platform === 'linux') {
      try { this.linuxSandbox = await createLinuxToolSandbox(this.user) }
      catch (error) {
        this.sandboxError = new Error('Linux 命令沙箱不可用：请以普通服务账号运行，安装 bubblewrap 并允许用户命名空间；不会直接执行命令。', { cause: error })
        this.ctx.logger.warn(this.sandboxError.message)
      }
      return
    }
    if (process.platform !== 'darwin') return
    const command = await confinedCommand({ ...this.user, bin: '', args: [] })
    this.policy = command.args[1] + `\n(deny file-write* (subpath ${JSON.stringify(this.user.home)}))\n`
  }
  constrained(spec, terminal = false) {
    if (this.user.integration) throw new Error('第三方接入仅允许通过授权 MCP 执行业务操作，不能运行本地命令或终端。')
    if (this.sandboxError) throw this.sandboxError
    if (!this.policy && !this.linuxSandbox) throw new Error('当前系统尚未配置用户工具沙箱，不能执行本地命令。')
    confinedPath(this.user.workspaceRoot, spec.cwd)
    if (this.linuxSandbox) return this.linuxSandbox.wrap(spec, terminal)
    // Explicit tombstones prevent the underlying native provider from inheriting Host secrets.
    const env = Object.fromEntries(Object.keys(process.env).map(key => [key, undefined]))
    for (const [key, value] of Object.entries(spec.env ?? {})) {
      if (!/(KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL|AUTH|DSH_|GOOCI_)/i.test(key)) env[key] = value
    }
    Object.assign(env, { PATH: process.env.PATH, HOME: this.user.root, TMPDIR: this.user.temp, DSH_HOME: this.user.home })
    return { ...spec, argv: ['/usr/bin/sandbox-exec', '-p', this.policy, ...spec.argv], env }
  }
  spawn(spec) { return super.spawn(this.constrained(spec)) }
  spawnTerminal(spec) { return super.spawnTerminal(this.constrained(spec, true)) }
}
