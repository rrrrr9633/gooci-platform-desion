import { spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { glob, lstat, mkdir, mkdtemp, readFile, readdir, realpath, rename, rm, writeFile } from 'node:fs/promises'
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import { parseArgs } from 'node:util'

export const projectRoot = resolve(import.meta.dirname, '..')
const caches = ['.cache', '.turbo', '.vite', '.parcel-cache', '.typecheck', '.eslintcache']
const skipped = new Set(['node_modules', '.git', '.artifacts', '.local', 'coverage', ...caches])
const missing = error => error.code === 'ENOENT'
function inside(root, path) {
  const part = relative(root, path)
  return part !== '' && part !== '..' && !part.startsWith('..' + sep) && !isAbsolute(part)
}
async function exists(path) {
  try { return await lstat(path) } catch (error) { if (missing(error)) return undefined; throw error }
}

/** rm may unlink a final symlink, but must never traverse a symlinked parent. */
async function ownedTarget(root, path) {
  root = await realpath(root)
  path = resolve(path)
  if (!inside(root, path)) throw new Error('Refusing a path outside this workspace: ' + path)
  let parent = dirname(path)
  while (!await exists(parent)) parent = dirname(parent)
  const canonical = await realpath(parent)
  if (canonical !== root && !inside(root, canonical)) throw new Error('Refusing a symlinked parent outside this workspace: ' + path)
  return path
}

export async function components(root) {
  root = await realpath(root)
  const manifest = JSON.parse(await readFile(join(root, 'package.json'), 'utf8'))
  const patterns = Array.isArray(manifest.workspaces) ? manifest.workspaces : manifest.workspaces?.packages
  if (!patterns?.length) throw new Error('No workspace components declared')
  const found = new Map()
  for (const pattern of patterns) {
    if (isAbsolute(pattern) || pattern.split(/[\\/]/).includes('..') || pattern.startsWith('!')) throw new Error('Unsupported workspace pattern: ' + pattern)
    for await (const filename of glob(pattern.replace(/\/$/, '') + '/package.json', { cwd: root })) {
      const path = resolve(root, dirname(filename))
      if (!inside(root, await realpath(path)) || relative(root, path).split(sep).includes('node_modules')) throw new Error('Component is outside this workspace: ' + path)
      const manifest = JSON.parse(await readFile(join(path, 'package.json'), 'utf8'))
      if (!manifest.name || !manifest.version) throw new Error('Component requires name and version: ' + path)
      if (found.has(manifest.name) && found.get(manifest.name).path !== path) throw new Error('Duplicate component name: ' + manifest.name)
      found.set(manifest.name, { path, manifest })
    }
  }
  if (!found.size) throw new Error('Workspace patterns matched no components')
  const sorted = [], visited = new Set(), visiting = new Set()
  function visit(name) {
    if (visited.has(name)) return
    if (visiting.has(name)) throw new Error('Component dependency cycle: ' + [...visiting, name].join(' -> '))
    visiting.add(name)
    const item = found.get(name)
    const dependencies = { ...item.manifest.dependencies, ...item.manifest.devDependencies, ...item.manifest.optionalDependencies }
    for (const dependency of Object.keys(dependencies).sort()) if (found.has(dependency)) visit(dependency)
    visiting.delete(name); visited.add(name); sorted.push(item)
  }
  for (const name of [...found.keys()].sort()) visit(name)
  return sorted
}

export async function cleanPlan(root, mode = 'all') {
  if (!['all', 'cache', 'modules'].includes(mode)) throw new Error('Invalid clean mode: ' + mode)
  root = await realpath(root)
  const packages = await components(root)
  const targets = new Set()
  for (const directory of [root, ...packages.map(item => item.path)]) {
    if (mode !== 'cache') targets.add(join(directory, 'node_modules'))
    if (mode !== 'modules') {
      for (const name of caches) targets.add(join(directory, name))
      if (mode === 'cache') {
        const modules = await exists(join(directory, 'node_modules'))
        if (modules?.isDirectory() && !modules.isSymbolicLink()) {
          for (const name of ['.cache', '.vite', '.parcel-cache']) targets.add(join(directory, 'node_modules', name))
        }
      }
      for (const entry of await readdir(directory, { withFileTypes: true })) {
        if (entry.name.endsWith('.tsbuildinfo') && !entry.isDirectory()) targets.add(join(directory, entry.name))
      }
    }
  }
  if (mode === 'all') targets.add(join(root, '.artifacts/build'))
  const planned = []
  // Validate the complete plan before removing anything.
  for (const path of targets) if (await exists(path)) planned.push(await ownedTarget(root, path))
  return planned.sort()
}
export async function clean(root, { mode = 'all', dryRun = false, log = console.log } = {}) {
  const planned = await cleanPlan(root, mode)
  for (const path of planned) {
    log(`${dryRun ? '[预览] 清理' : '清理'} ${relative(root, path)}`)
    if (!dryRun) await rm(path, { recursive: true, force: true })
  }
  log(`清理${dryRun ? '计划' : '完成'}：${planned.length} 项`)
  return planned
}

function environment(root) {
  return { ...process.env, NODE_COMPILE_CACHE: join(root, '.cache/node'), npm_config_cache: join(root, '.cache/npm') }
}
function run(command, args, cwd, { capture = false, env = process.env } = {}) {
  return new Promise((resolvePromise, reject) => {
    const child = spawn(command, args, { cwd, env, stdio: capture ? ['ignore', 'pipe', 'pipe'] : 'inherit', shell: false })
    let output = '', errors = ''
    if (capture) { child.stdout.on('data', data => { output += data }); child.stderr.on('data', data => { errors += data }) }
    child.once('error', reject)
    child.once('exit', (code, signal) => {
      if (code === 0) resolvePromise(output)
      else reject(new Error(`${command} ${args.join(' ')} failed (${code ?? signal})${errors ? '\n' + errors : ''}${capture && output ? '\n' + output : ''}`))
    })
  })
}
function pnpm(args, cwd, options = {}) {
  const executable = process.env.npm_execpath
  if (executable && /pnpm/i.test(basename(executable))) {
    return /\.[cm]?js$/.test(executable)
      ? run(process.execPath, [executable, ...args], cwd, options)
      : run(executable, args, cwd, options)
  }
  return run('pnpm', args, cwd, options)
}
async function javascriptFiles(directory, files = []) {
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    if (skipped.has(entry.name)) continue
    const path = join(directory, entry.name)
    if (entry.isDirectory()) await javascriptFiles(path, files)
    else if (entry.isFile() && /\.(mjs|cjs|js)$/.test(entry.name)) files.push(path)
  }
  return files
}
function entryFiles(value) {
  if (typeof value === 'string') return [value]
  if (Array.isArray(value)) return value.flatMap(entryFiles)
  return value && typeof value === 'object' ? Object.values(value).flatMap(entryFiles) : []
}
async function validateEntries(item) {
  const { manifest, path } = item
  const entries = [...entryFiles(manifest.exports), manifest.main, manifest.types, ...entryFiles(manifest.dsh?.bundle?.patch)].filter(Boolean)
  for (const entry of entries) {
    if (entry.includes('*')) continue
    const target = resolve(path, entry)
    if (!inside(path, target) || !(await exists(target))?.isFile() || !inside(path, await realpath(target))) throw new Error(`${manifest.name}: missing or invalid runtime entry ${entry}`)
  }
}

export async function build(root, { dryRun = false, log = console.log } = {}) {
  root = await realpath(root)
  const packages = await components(root)
  if (dryRun) {
    for (const item of packages) log(`[预览] ${item.manifest.name}: ${item.manifest.scripts?.build ? 'build' : item.manifest.scripts?.bundle ? 'bundle' : '原生 JavaScript 校验'} -> pnpm pack`)
    return []
  }
  const output = await ownedTarget(root, join(root, '.artifacts/build'))
  if ((await exists(output))?.isSymbolicLink()) throw new Error('Build output must not be a symbolic link')
  const parent = dirname(output)
  await mkdir(parent, { recursive: true })
  const stage = await mkdtemp(join(parent, '.build-stage-'))
  const report = [], env = environment(root)
  try {
    for (const item of packages) {
      const { manifest, path } = item
      const script = manifest.scripts?.build ? 'build' : manifest.scripts?.bundle ? 'bundle' : undefined
      log(`构建 ${manifest.name}${script ? ` (${script})` : ' (原生 JavaScript)'}`)
      if (script) await pnpm(['run', script], path, { env })
      else {
        const typedSources = []
        for await (const file of glob('**/*.{ts,tsx,jsx}', { cwd: path, exclude: ['node_modules/**', '**/*.d.ts'] })) typedSources.push(file)
        if (typedSources.length) throw new Error(`${manifest.name}: TypeScript/JSX sources require a build or bundle script`)
      }
      const sourceFiles = await javascriptFiles(path)
      for (const file of sourceFiles) await run(process.execPath, ['--check', file], path, { capture: true, env })
      await validateEntries(item)
      const packed = JSON.parse(await pnpm(['pack', '--pack-destination', stage, '--json'], path, { capture: true, env }))
      const tarball = resolve(stage, packed.filename)
      if (!inside(stage, tarball)) throw new Error('Package archive is outside the build directory')
      const files = packed.files.map(file => file.path)
      for (const file of files) if (file.split('/').some(part => part === '.env' || part.startsWith('.env.'))) throw new Error('Refusing to package environment files: ' + manifest.name)
      report.push({ name: manifest.name, version: manifest.version, archive: basename(tarball), sha256: createHash('sha256').update(await readFile(tarball)).digest('hex'), files })
    }
    await writeFile(join(stage, 'manifest.json'), JSON.stringify({ builtAt: new Date().toISOString(), components: report }, null, 2) + '\n')
    // Keep the previous successful archives until every component has passed.
    await rm(output, { recursive: true, force: true })
    await rename(stage, output)
    log(`构建完成：${report.length} 个组件，产物位于 .artifacts/build/`)
    return report
  } finally { await rm(stage, { recursive: true, force: true }) }
}
export async function rebuild(root, options = {}) {
  await clean(root, options)
  if (options.dryRun) {
    (options.log ?? console.log)(`[预览] pnpm install --frozen-lockfile${options.offline ? ' --offline' : ''}`)
    return build(root, options)
  }
  await pnpm(['install', '--frozen-lockfile', ...options.offline ? ['--offline'] : []], root, { env: environment(root) })
  return build(root, options)
}

if (import.meta.main) {
  try {
    const { values, positionals } = parseArgs({ options: { 'dry-run': { type: 'boolean' }, offline: { type: 'boolean' }, mode: { type: 'string', default: 'all' } }, allowPositionals: true })
    if (positionals.length !== 1 || !['clean', 'build', 'rebuild'].includes(positionals[0])) throw new Error('Usage: workspace-tasks.mjs clean|build|rebuild [--mode all|cache|modules] [--dry-run] [--offline]')
    const task = { clean, build, rebuild }[positionals[0]]
    await task(projectRoot, { dryRun: values['dry-run'], offline: values.offline, mode: values.mode })
  } catch (error) { console.error(error.message); process.exitCode = 1 }
}
