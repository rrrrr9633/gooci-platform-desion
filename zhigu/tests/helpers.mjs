import { spawn } from 'node:child_process'
import { prepareProfile, dshBin, pluginRoot } from '../scripts/profile.mjs'

/** Boot the real Cordis plugin composition through the supported dsh CLI. */
export async function startApp(home, env = {}, extraArgs = [], { host } = {}) {
  await prepareProfile(home)
  const entry = host ? ['web', '--host', host] : ['--profile', 'web']
  const child = spawn(process.execPath, [dshBin, ...extraArgs, ...entry, '--port', '0', '--no-open'], {
    cwd: pluginRoot,
    env: { PATH: process.env.PATH, DSH_HOME: home, DSH_TELEMETRY_DISABLED: '1', ...env },
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  let stderr = '', stdout = '', exitCode
  const exited = new Promise(resolve => child.once('exit', (code, signal) => { exitCode = { code, signal }; resolve(exitCode) }))
  child.stderr.on('data', data => { stderr += data.toString() })
  const close = async () => {
    if (exitCode) return exitCode
    child.kill('SIGTERM')
    const timer = setTimeout(() => child.kill('SIGKILL'), 5000)
    try { return await exited } finally { clearTimeout(timer) }
  }
  try {
    const url = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => { reject(new Error(`App startup timeout: ${stderr}`)) }, 30_000)
      child.on('error', error => { clearTimeout(timer); reject(error) })
      child.once('exit', () => { clearTimeout(timer); reject(new Error(`App exited before ready: ${stderr}`)) })
      child.stdout.on('data', data => {
        stdout += data.toString()
        const line = stdout.split('\n').find(line => line.startsWith('dsh web: '))
        if (line) { clearTimeout(timer); resolve(line.slice('dsh web: '.length).replace(/\/$/, '')) }
      })
    })
    return { url, close, stderr: () => stderr, stdout: () => stdout, pid: child.pid, exited }
  } catch (error) { await close(); throw error }
}

export function client(app, initialCookie) {
  let cookie = initialCookie ?? ''
  return {
    get cookie() { return cookie },
    diagnostics: () => app.stderr() + app.stdout(),
    async request(path, method = 'GET', body, options = {}) {
      const response = await fetch(`${app.url}${path}`, {
        method, redirect: 'manual', signal: AbortSignal.timeout(45_000),
        headers: { ...(cookie ? { cookie } : {}), ...(!['GET', 'HEAD'].includes(method) ? { origin: app.url } : {}), ...(body ? { 'content-type': 'application/json' } : {}), ...options.headers },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      })
      const setCookie = response.headers.get('set-cookie')
      if (setCookie) cookie = setCookie.split(';')[0]
      const text = await response.text()
      return { status: response.status, headers: response.headers, text, body: response.headers.get('content-type')?.includes('application/json') ? JSON.parse(text) : undefined }
    },
  }
}
