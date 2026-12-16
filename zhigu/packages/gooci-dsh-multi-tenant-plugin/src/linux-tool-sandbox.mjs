import { access, lstat, realpath } from 'node:fs/promises'
import { constants } from 'node:fs'
import { dirname, join, relative, isAbsolute, resolve } from 'node:path'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { SUBPROCESS_CONTROL_ENV } from '@deepseek-ai/dsh-subprocess/control'

const execute = promisify(execFile)
const executable = '/usr/bin/bwrap'
const secret = /(KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL|AUTH|DSH_|GOOCI_)/i

function contains(root, path) {
  const part = relative(root, path)
  return part === '' || (!part.startsWith('..' + '/') && part !== '..' && !isAbsolute(part))
}

/** Nothing from the Host environment may influence the sandbox launcher itself. */
export function launcherEnvironment() {
  return { ...Object.fromEntries(Object.keys(process.env).map(key => [key, undefined])), PATH: '/usr/bin:/bin', LANG: 'C.UTF-8' }
}

/** Build a namespace from explicit mounts, never from a bind of the Host root. */
export async function createLinuxToolSandbox(user) {
  await access(executable, constants.X_OK)
  if (process.getuid?.() === 0) throw new Error('请使用普通 Linux 服务账号运行 DSH，不要以 root 运行。')
  const userRoot = await realpath(user.root)
  const usersRoot = dirname(userRoot)
  for (const path of [user.root, user.workspaceRoot, user.temp]) {
    const info = await lstat(path)
    if (!info.isDirectory() || info.isSymbolicLink() || await realpath(path) !== resolve(path)) throw new Error('用户执行目录必须是实际目录。')
  }
  const mounts = []
  const candidates = ['/usr', '/bin', '/sbin', '/lib', '/lib64', '/etc/ld.so.cache', '/etc/localtime',
    '/etc/ssl/certs', process.execPath,
    ...['apps', 'packages', 'vendor', 'node_modules', 'native'].map(name => join(user.harnessRoot, name)),
    ...['packages', 'libs', 'node_modules'].map(name => join(user.pluginRoot, name))]
  for (const path of [...new Set(candidates)]) {
    let canonical
    try { canonical = await realpath(path) } catch (error) { if (error.code === 'ENOENT') continue; throw error }
    if (contains(canonical, usersRoot) || contains(usersRoot, canonical)) throw new Error('系统或依赖挂载不能包含个人数据目录。')
    mounts.push('--ro-bind', canonical, path)
  }
  const base = ['--unshare-user', '--unshare-pid', '--unshare-ipc', '--unshare-net', '--unshare-uts', '--unshare-cgroup',
    '--disable-userns', '--cap-drop', 'ALL', '--die-with-parent', '--hostname', 'gooci-tool',
    '--proc', '/proc', '--dev', '/dev', '--tmpfs', '/tmp', ...mounts,
    '--bind', user.workspaceRoot, user.workspaceRoot, '--bind', user.temp, user.temp]
  const toolPath = `${dirname(process.execPath)}:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin`
  const sandbox = {
    wrap(spec, terminal = false) {
      // Native spawnTerminal allocates a dedicated PTY. Preserve its controlling
      // terminal for job control; ordinary commands detach from any Host terminal.
      const args = [...base, ...terminal ? [] : ['--new-session'], '--clearenv']
      const env = {}
      for (const [key, value] of Object.entries(spec.env ?? {})) {
        if (typeof value === 'string' && !secret.test(key)) env[key] = value
      }
      Object.assign(env, { PATH: toolPath, HOME: user.workspaceRoot, TMPDIR: user.temp, DSH_HOME: user.home, LANG: 'C.UTF-8',
        ...(terminal ? { TERM: spec.terminalType } : {}) })
      for (const [key, value] of Object.entries(env)) args.push('--setenv', key, value)
      // Bubblewrap passes inherited descriptors to its payload; the native
      // provider opens only stdio and the explicitly requested control pipe.
      if (spec.stdio?.control === 'pipe') args.push('--setenv', SUBPROCESS_CONTROL_ENV, 'pipe')
      args.push('--chdir', spec.cwd, '--', ...spec.argv)
      return { ...spec, argv: [executable, ...args], env: launcherEnvironment() }
    },
  }
  const probe = sandbox.wrap({ argv: ['/bin/true'], cwd: user.workspaceRoot })
  await execute(probe.argv[0], probe.argv.slice(1), { env: probe.env, cwd: user.workspaceRoot, timeout: 5000, maxBuffer: 8192 })
  return sandbox
}
