import { access, chmod, copyFile, cp, lstat, mkdir, readFile, readdir, realpath, rm, symlink, writeFile } from 'node:fs/promises'
import { existsSync } from 'node:fs'
import { createRequire } from 'node:module'
import { createHash } from 'node:crypto'
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs, promisify } from 'node:util'
import { execFile } from 'node:child_process'

const execute = promisify(execFile)
const pluginRoot = fileURLToPath(new URL('../', import.meta.url))
const projectRoot = resolve(pluginRoot, '..')
const harnessRoot = join(projectRoot, 'deepseek-harness')
const npmRequire = createRequire(join(dirname(dirname(process.execPath)), 'lib/node_modules/npm/package.json'))
const packlist = npmRequire('npm-packlist')
const semver = npmRequire('semver')
const yaml = createRequire(join(harnessRoot, 'apps/cli/package.json'))('js-yaml')

function within(parent, child) {
  const part = relative(parent, child)
  return part === '' || (!part.startsWith('..' + sep) && part !== '..' && !isAbsolute(part))
}

function compatible(manifest, target) {
  return [['os', target.platform], ['cpu', target.arch], ['libc', 'glibc']].every(([key, value]) => {
    const allowed = manifest[key]
    return !allowed || (!allowed.includes('!' + value) && (!allowed.some(item => !item.startsWith('!')) || allowed.includes(value)))
  })
}

async function json(path) { return JSON.parse(await readFile(path, 'utf8')) }

async function downloaded(url) {
  let failure
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      const response = await fetch(url, { signal: AbortSignal.timeout(60_000) })
      if (!response.ok) throw new Error(`${response.status} downloading ${url}`)
      return Buffer.from(await response.arrayBuffer())
    } catch (error) { failure = error }
  }
  throw failure
}

function verify(bytes, integrity) {
  const [algorithm, expected] = integrity.split('-', 2)
  if (!['sha512', 'sha256', 'sha1'].includes(algorithm) || createHash(algorithm).update(bytes).digest('base64') !== expected) {
    throw new Error('Downloaded artifact integrity mismatch')
  }
}

/** Create a production closure without changing either development installation. */
export async function packagePortable({ arch = 'x64', platform = 'linux', nodeVersion = '24.21.0', output, discoverOnly = false } = {}) {
  if (platform !== 'linux' || !['x64', 'arm64'].includes(arch)) throw new Error('Supported targets: linux-x64 and linux-arm64 (glibc)')
  const target = { platform, arch }
  const artifacts = join(pluginRoot, '.artifacts/portable')
  const cache = join(artifacts, 'cache')
  const destination = resolve(output ?? join(artifacts, `gooci-dsh-${platform}-${arch}`))
  if (!within(artifacts, destination) || destination === artifacts || within(destination, cache)) throw new Error('Output must be a dedicated directory under .artifacts/portable')
  await mkdir(cache, { recursive: true })
  const lock = yaml.load(await readFile(join(harnessRoot, 'pnpm-lock.yaml'), 'utf8'))
  const packages = new Map(), queue = [], downloads = [], skipped = []

  async function resolveInstalled(name, from) {
    for (let path = from;; path = dirname(path)) {
      const candidate = join(path, 'node_modules', name)
      if (existsSync(join(candidate, 'package.json'))) return realpath(candidate)
      if (dirname(path) === path) return undefined
    }
  }

  function locked(name, range) {
    const matches = Object.entries(lock.packages).filter(([key]) => key.startsWith(name + '@'))
      .map(([key, metadata]) => ({ version: key.slice(name.length + 1), metadata }))
      .filter(item => semver.valid(item.version) && semver.satisfies(item.version, range))
      .sort((a, b) => semver.rcompare(a.version, b.version))
    if (matches.length > 1 && matches[0].version !== matches[1].version) throw new Error(`Ambiguous missing dependency ${name}@${range}; build on the target platform or use an exact version`)
    return matches[0]
  }

  async function fetchPackage(name, version, integrity) {
    const key = name.replaceAll('/', '+') + '@' + version
    const root = join(cache, 'npm', key)
    const record = join(root, 'artifact.json')
    if (!existsSync(record)) {
      const metadata = JSON.parse(await downloaded(`https://registry.npmjs.org/${encodeURIComponent(name)}/${version}`))
      if (metadata.name !== name || metadata.version !== version) throw new Error('Registry returned a different package')
      const expected = integrity ?? metadata.dist.integrity
      if (!expected?.startsWith('sha512-')) throw new Error(`Missing SHA-512 integrity for ${name}@${version}`)
      const bytes = await downloaded(metadata.dist.tarball)
      verify(bytes, expected)
      await mkdir(root, { recursive: true })
      const archive = join(root, 'package.tgz')
      await writeFile(archive, bytes)
      await execute('tar', ['-xzf', archive, '-C', root])
      await writeFile(record, JSON.stringify({ name, version, integrity: expected, url: metadata.dist.tarball }) + '\n')
    }
    const data = await json(record)
    if (integrity && integrity !== data.integrity) throw new Error(`Cached integrity differs from lockfile: ${name}`)
    verify(await readFile(join(root, 'package.tgz')), data.integrity)
    if (!downloads.some(item => item.name === name && item.version === version)) downloads.push(data)
    return join(root, 'package')
  }

  async function add(source, destinationOverride) {
    source = await realpath(source)
    if (packages.has(source)) return packages.get(source)
    const manifest = await json(join(source, 'package.json'))
    if (!compatible(manifest, target)) return undefined
    let destinationPath = destinationOverride
    if (!destinationPath) {
      // Native ELF rpaths can refer to sibling packages (notably sharp/libvips).
      // Keep the conventional node_modules/@scope/name layout for downloaded target packages.
      if (within(cache, source)) destinationPath = join('deepseek-harness/node_modules/.gooci-portable/node_modules', manifest.name)
      else if (within(harnessRoot, source) || within(pluginRoot, source)) destinationPath = relative(projectRoot, source)
      else throw new Error(`Dependency outside the two projects: ${manifest.name}`)
    }
    if (queue.some(item => item.directory === destinationPath && item.source !== source)) throw new Error(`Two package versions require the same deployment directory: ${manifest.name}`)
    const item = { source, directory: destinationPath, manifest, dependencies: [] }
    packages.set(source, item); queue.push(item)
    return item
  }

  await add(join(harnessRoot, 'apps/cli'))
  for (const group of ['packages', 'libs']) {
    for (const entry of await readdir(join(pluginRoot, group), { withFileTypes: true })) {
      if (entry.isDirectory() && entry.name !== 'order-tools') await add(join(pluginRoot, group, entry.name))
    }
  }
  for (let index = 0; index < queue.length; index++) {
    const item = queue[index]
    const { manifest, source } = item
    const deps = { ...manifest.peerDependencies, ...manifest.dependencies, ...manifest.optionalDependencies }
    for (const [name, range] of Object.entries(deps)) {
      const optional = name in (manifest.optionalDependencies ?? {}) || manifest.peerDependenciesMeta?.[name]?.optional
      let resolved = await resolveInstalled(name, source)
      if (resolved) {
        const pkg = await json(join(resolved, 'package.json'))
        if (!compatible(pkg, target)) continue
        // Workspace platform packages contain source metadata; use their exact published native binaries.
        if (name === `@deepseek-ai/node-addon-system-${platform}-${arch}` && !existsSync(join(resolved, 'bin/glibc/system.node'))) {
          resolved = await fetchPackage(name, pkg.version)
        }
      } else {
        const selection = locked(name, range)
        if (!selection) {
          if (optional || name in (manifest.peerDependencies ?? {})) { skipped.push({ owner: manifest.name, name, reason: 'not installed' }); continue }
          throw new Error(`Missing required dependency ${manifest.name} -> ${name}@${range}`)
        }
        if (!compatible(selection.metadata, target)) continue
        resolved = await fetchPackage(name, selection.version, selection.metadata.resolution.integrity)
      }
      const child = await add(resolved)
      if (child) item.dependencies.push({ name, directory: child.directory })
    }
  }
  const inventory = queue.map(item => ({ name: item.manifest.name, version: item.manifest.version, directory: item.directory }))
  await writeFile(join(artifacts, `inventory-${platform}-${arch}.json`), JSON.stringify({ target, packages: inventory, downloads, skipped }, null, 2) + '\n')
  console.log(`Resolved ${queue.length} runtime packages; downloaded ${downloads.length} target packages`)
  if (discoverOnly) return { packages: inventory, downloads, skipped }
  await rm(destination, { recursive: true, force: true })
  await mkdir(destination, { recursive: true })
  for (const item of queue) {
    const tree = { path: item.source, package: item.manifest, isProjectRoot: true, edgesOut: new Map() }
    const files = await packlist(tree)
    for (const file of files) {
      if (file.split('/').some(part => part === '.env' || part.startsWith('.env.') || part === '.git') || /\.(map|tsbuildinfo)$/.test(file)) continue
      if (item.manifest.name === 'node-pty' && (file.startsWith('build/') || file.startsWith('prebuilds/') && !file.startsWith(`prebuilds/${platform}-${arch}/`))) continue
      const from = join(item.source, file), to = join(destination, item.directory, file)
      if (!within(item.source, await realpath(from))) throw new Error(`Package file escapes its directory: ${item.manifest.name}/${file}`)
      await mkdir(dirname(to), { recursive: true })
      await copyFile(from, to)
      await chmod(to, (await lstat(from)).mode & 0o777)
    }
    // Resolve dependencies entirely inside the archive with relative links, preserving shared module identity.
    for (const dependency of item.dependencies) {
      const link = join(destination, item.directory, 'node_modules', dependency.name)
      await mkdir(dirname(link), { recursive: true })
      await symlink(relative(dirname(link), join(destination, dependency.directory)), link, 'dir')
    }
  }
  for (const name of ['deepseek-harness', 'gooci-dsh-plugins']) {
    await writeFile(join(destination, name, 'package.json'), JSON.stringify({ private: true, type: 'module' }) + '\n')
  }
  // Native loader helpers resolve their caller's platform package from a shared
  // node_modules ancestor. Preserve that fallback without changing local version selection.
  const byName = new Map()
  for (const item of queue) byName.set(item.manifest.name, [...(byName.get(item.manifest.name) ?? []), item])
  for (const [name, candidates] of byName) {
    const original = await resolveInstalled(name, harnessRoot)
    const item = candidates.length === 1 ? candidates[0] : candidates.find(candidate => candidate.source === original)
    if (!item) continue
    const link = join(destination, 'deepseek-harness/node_modules', name)
    if (existsSync(link)) continue
    await mkdir(dirname(link), { recursive: true })
    await symlink(relative(dirname(link), join(destination, item.directory)), link, 'dir')
  }
  const nodeName = `node-v${nodeVersion}-${platform}-${arch}.tar.xz`
  const nodeArchive = join(cache, nodeName)
  const sums = (await downloaded(`https://nodejs.org/dist/v${nodeVersion}/SHASUMS256.txt`)).toString()
  const expectedHash = sums.split('\n').find(line => line.endsWith('  ' + nodeName))?.split(/\s+/)[0]
  if (!expectedHash) throw new Error(`Node release does not include ${nodeName}`)
  if (!existsSync(nodeArchive)) await writeFile(nodeArchive, await downloaded(`https://nodejs.org/dist/v${nodeVersion}/${nodeName}`))
  if (createHash('sha256').update(await readFile(nodeArchive)).digest('hex') !== expectedHash) throw new Error('Node archive SHA-256 mismatch')
  const nodeDirectory = join(cache, nodeName.slice(0, -7))
  if (!existsSync(join(nodeDirectory, 'bin/node'))) await execute('tar', ['-xJf', nodeArchive, '-C', cache])
  await mkdir(join(destination, 'runtime/bin'), { recursive: true })
  await copyFile(join(nodeDirectory, 'bin/node'), join(destination, 'runtime/bin/node'))
  await chmod(join(destination, 'runtime/bin/node'), 0o755)
  await copyFile(join(nodeDirectory, 'LICENSE'), join(destination, 'runtime/LICENSE'))
  await cp(join(pluginRoot, 'scripts/portable'), join(destination, 'bin'), { recursive: true })
  await chmod(join(destination, 'bin/start'), 0o755)
  await chmod(join(destination, 'bin/check'), 0o755)
  await mkdir(join(destination, 'config'), { recursive: true })
  await writeFile(join(destination, 'config/dsh.env.example'), 'DSH_HOME=/srv/gooci-dsh/data\nGOOCI_PUBLIC_ORIGIN=http://127.0.0.1:3080\nGOOCI_ADMIN_USERNAME=admin\nGOOCI_ADMIN_PASSWORD=\nDSH_HOST=127.0.0.1\nDSH_PORT=3080\n')
  const revision = async root => (await execute('git', ['rev-parse', 'HEAD'], { cwd: root })).stdout.trim()
  const report = { format: 1, target, nodeVersion, nodeArchiveSha256: expectedHash, builtAt: new Date().toISOString(), harnessRevision: await revision(harnessRoot), pluginsRevision: await revision(pluginRoot), packages: inventory, downloads, skipped }
  await writeFile(join(destination, 'manifest.json'), JSON.stringify(report, null, 2) + '\n')
  await writeFile(join(destination, 'README.txt'), 'Gooci DSH portable runtime\n\nSet DSH_ENV_FILE to an external configuration file; run bin/check and bin/start.\nKeep DSH_HOME outside this release directory. The first start initializes only local profile links and data, without npm/pnpm or compilation.\nLinux requires Bubblewrap >= 0.8, a non-root service account and permission to create the required namespaces.\nUse a fixed installation path for this release series; existing personal profile links are validated and never silently redirected.\n')
  const archive = destination + '.tar.gz'
  await execute('tar', ['--no-xattrs', '--no-acls', '-czf', archive, '-C', dirname(destination), destination.split(sep).at(-1)], { env: { ...process.env, COPYFILE_DISABLE: '1' }, maxBuffer: 1024 * 1024 })
  const sha256 = createHash('sha256').update(await readFile(archive)).digest('hex')
  await writeFile(archive + '.sha256', `${sha256}  ${archive.split(sep).at(-1)}\n`)
  console.log(JSON.stringify({ archive, sha256, packages: queue.length }))
  return { archive, sha256, report }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const { values } = parseArgs({ options: { arch: { type: 'string', default: 'x64' }, 'node-version': { type: 'string', default: '24.21.0' }, 'discover-only': { type: 'boolean' }, output: { type: 'string' } } })
  await packagePortable({ arch: values.arch, nodeVersion: values['node-version'], discoverOnly: values['discover-only'], output: values.output })
}
