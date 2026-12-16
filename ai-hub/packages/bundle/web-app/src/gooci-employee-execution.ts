import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { directoryForEmployees, personalWorkspace, type WorkspaceOwner } from './gooci-personal-workspace.ts'

export class EmployeeWorkerUnavailable extends Error {}

/** Only a trusted server may supply storage, authenticated owner and locally provisioned image ID. Missing worker prerequisites never permit host execution. */
export async function employeeExecution(storage: string, owner: WorkspaceOwner, image: string) {
  if (!/^sha256:[a-f0-9]{64}$/.test(image)) throw new EmployeeWorkerUnavailable('未配置可信的隔离镜像')
  const workspace = await personalWorkspace(await directoryForEmployees(storage), owner)
  const root = await workspace.locate([])
  if (/[\r\n,"]/.test(root)) throw new Error('无效的个人目录')
  const uid = process.getuid?.()
  const gid = process.getgid?.()
  if (!uid || !gid) throw new EmployeeWorkerUnavailable('需要非特权执行账户')

  async function launch(parts: readonly string[], argv: string[], tty: boolean, signal?: AbortSignal) {
    signal?.throwIfAborted()
    const cwd = await workspace.locate(parts)
    const name = `gooci-personal-${randomUUID()}`
    const args = ['run', '--rm', '--pull=never', '--name', name, '--network=none', '--read-only',
      '--cap-drop=ALL', '--security-opt=no-new-privileges', '--pids-limit=128', '--memory=512m', '--cpus=1',
      '--tmpfs=/tmp:rw,nosuid,nodev,size=64m', '--user', `${uid}:${gid}`, '--env', 'HOME=/tmp',
      '--mount', `type=bind,source=${root},target=/work`, '--workdir', `/work${cwd.slice(root.length)}`,
      '--interactive', ...(tty ? ['--tty'] : []), '--entrypoint', '/bin/sh', image, ...argv]
    signal?.throwIfAborted()
    return { name, args }
  }

  async function run(parts: readonly string[], argv: string[], input: Buffer, signal?: AbortSignal) {
    const { name, args } = await launch(parts, argv, false, signal)
    signal?.throwIfAborted()
    return new Promise<Buffer>((resolve, reject) => {
      const child = spawn('docker', args, { shell: false, stdio: 'pipe' })
      let stopped = false
      const output: Buffer[] = []
      let size = 0
      function stop() {
        if (stopped) return
        stopped = true
        child.kill('SIGKILL')
        const cleanup = spawn('docker', ['rm', '-f', name], { stdio: 'ignore', timeout: 10000 })
        cleanup.on('error', () => reject(new Error('隔离环境回收失败')))
        cleanup.on('close', () => reject(new Error('已中止隔离任务')))
      }
      const timer = setTimeout(stop, 60000)
      signal?.addEventListener('abort', stop, { once: true })
      child.stdout.on('data', (chunk: Buffer) => {
        size += chunk.length
        if (size > 8 * 1024 * 1024) stop()
        else output.push(chunk)
      })
      child.stderr.resume()
      child.stdin.on('error', () => { /* The child exit status determines the result. */ })
      child.stdin.end(input)
      child.on('error', () => reject(new EmployeeWorkerUnavailable('隔离环境不可用')))
      child.on('close', code => {
        clearTimeout(timer)
        signal?.removeEventListener('abort', stop)
        if (stopped) return
        // Docker reserves 125–127 for failures to start the container or its entry point.
        if (code === 125 || code === 126 || code === 127) reject(new EmployeeWorkerUnavailable('隔离环境不可用'))
        else if (code !== 0) reject(new Error('隔离任务执行失败'))
        else resolve(Buffer.concat(output))
      })
    })
  }

  function filename(name: string) {
    if (!name || name === '.' || name === '..' || /[\0/\\]/.test(name)) throw new Error('无效文件名')
    return `./${name}`
  }
  return {
    /** Only the server's PTY provider may use this launch description. Close the named container on disconnect. */
    async terminal(parts: readonly string[], signal?: AbortSignal) {
      const { name, args } = await launch(parts, ['-i'], true, signal)
      signal?.throwIfAborted()
      return {
        executable: 'docker', args,
        close: () => new Promise<void>((resolve, reject) => {
          const child = spawn('docker', ['rm', '-f', name], { stdio: 'ignore', timeout: 10000 })
          child.once('error', () => reject(new Error('隔离终端不可用')))
          child.once('close', code => {
            if (code === 0) resolve()
            else reject(new Error('隔离终端回收失败'))
          })
        }),
      }
    },
    read(parts: readonly string[], name: string, signal?: AbortSignal) {
      return run(parts, ['-c', 'test -f "$1" && test ! -L "$1" && cat "$1"', 'read', filename(name)], Buffer.alloc(0), signal)
    },
    async write(parts: readonly string[], name: string, data: Buffer, signal?: AbortSignal) {
      if (data.length > 8 * 1024 * 1024) throw new Error('文件过大')
      await run(parts, ['-c', 'umask 077; tmp=$(mktemp ./.write.XXXXXXXX) || exit 1; trap \'rm -f "$tmp"\' EXIT; cat > "$tmp" && mv -fT "$tmp" "$1"', 'write', filename(name)], data, signal)
    },
    command(parts: readonly string[], script: string, signal?: AbortSignal) {
      return run(parts, ['-c', script], Buffer.alloc(0), signal)
    },
  }
}
