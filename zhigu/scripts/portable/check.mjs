import { mkdtemp, mkdir, readFile, rm } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const release = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const args = process.argv.slice(2)
if (args.some(arg => arg !== '--native-only')) throw new Error('Usage: bin/check [--native-only]')
const nativeOnly = args.includes('--native-only')
const manifest = JSON.parse(await readFile(join(release, 'manifest.json'), 'utf8'))
if (process.platform !== manifest.target.platform || process.arch !== manifest.target.arch) throw new Error('Wrong platform or CPU')
if (process.getuid?.() === 0) throw new Error('Run this check as the intended non-root service account')
const harnessRoot = join(release, 'deepseek-harness')
const pluginRoot = join(release, 'gooci-dsh-plugins')
createRequire(join(harnessRoot, 'apps/cli/package.json'))('node-addon-require-builtin')
const require = createRequire(join(harnessRoot, 'packages/subprocess/subprocess-local/package.json'))
const pty = require('node-pty')
const terminal = pty.spawn('/bin/sh', ['-c', 'printf PORTABLE_PTY_OK'], { name: 'xterm', cwd: tmpdir(), env: { PATH: '/usr/bin:/bin' } })
await new Promise((resolve, reject) => {
  let text = ''
  const timer = setTimeout(() => { terminal.kill(); reject(new Error('PTY probe timed out')) }, 5000)
  terminal.onData(chunk => { text += chunk })
  terminal.onExit(({ exitCode }) => { clearTimeout(timer); exitCode === 0 && text.includes('PORTABLE_PTY_OK') ? resolve() : reject(new Error('PTY probe failed: ' + text)) })
})
const sharp = createRequire(join(harnessRoot, 'packages/attachment/attachment-local/package.json'))('sharp')
await sharp({ create: { width: 1, height: 1, channels: 4, background: '#ffffff' } }).png().toBuffer()
const checks = ['native module loader', 'native PTY', 'native image processing']
if (!nativeOnly) {
  const { createLinuxToolSandbox } = await import(pathToFileURL(join(pluginRoot, 'packages/gooci-dsh-multi-tenant-plugin/src/linux-tool-sandbox.mjs')))
  const root = await mkdtemp(join(tmpdir(), 'gooci-portable-check-'))
  try {
    const workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp')
    await mkdir(workspaceRoot); await mkdir(temp)
    await createLinuxToolSandbox({ root, workspaceRoot, temp, home: join(root, 'dsh'), harnessRoot, pluginRoot })
    checks.push('Bubblewrap namespaces')
  } finally { await rm(root, { recursive: true, force: true }) }
}
console.log(JSON.stringify({ ok: true, node: process.version, platform: process.platform, arch: process.arch, checks, sandbox: nativeOnly ? 'not-tested' : 'passed' }))
