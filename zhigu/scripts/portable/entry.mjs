import { mkdir, readFile, realpath, symlink, writeFile } from 'node:fs/promises'
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

export function isInside(parent, child) {
  const part = relative(parent, child)
  return part === '' || part !== '..' && !part.startsWith('..' + sep) && !isAbsolute(part)
}

async function writeNew(path, body) {
  try { await writeFile(path, body, { flag: 'wx', mode: 0o600 }) }
  catch (error) { if (error.code !== 'EEXIST') throw error }
}

/** Initialize links and pure-data profile metadata only; no package-manager invocation. */
export async function initializeProfile(release, home) {
  release = await realpath(release)
  if (!isAbsolute(home)) throw new Error('DSH_HOME must be an absolute path')
  if (isInside(release, resolve(home))) throw new Error('DSH_HOME must be outside the release directory')
  const missing = []
  let ancestor = home
  for (;;) {
    try { home = join(await realpath(ancestor), ...missing.reverse()); break }
    catch (error) {
      if (error.code !== 'ENOENT') throw error
      missing.push(basename(ancestor)); ancestor = dirname(ancestor)
    }
  }
  if (isInside(release, home)) throw new Error('DSH_HOME resolves inside the release directory')
  await mkdir(home, { recursive: true, mode: 0o700 })
  home = await realpath(home)
  if (isInside(release, home)) throw new Error('DSH_HOME resolves inside the release directory')
  const profile = join(home, 'profiles/web')
  await mkdir(profile, { recursive: true, mode: 0o700 })
  await writeNew(join(home, 'profiles/package.json'), '{"private":true,"type":"module"}\n')
  const inventory = JSON.parse(await readFile(join(release, 'manifest.json'), 'utf8'))
  for (const item of inventory.packages.filter(item => item.name.startsWith('@gooci/'))) {
    const target = resolve(release, item.directory)
    if (!isInside(release, target)) throw new Error('Invalid package directory in release manifest')
    const link = join(profile, 'node_modules', item.name)
    await mkdir(dirname(link), { recursive: true, mode: 0o700 })
    try { await symlink(relative(dirname(link), target), link, 'dir') }
    catch (error) {
      if (error.code !== 'EEXIST') throw error
      if (await realpath(link) !== await realpath(target)) throw new Error(`Profile dependency ${item.name} belongs to another installation; keep the installation path stable or migrate explicitly`)
    }
  }
  await writeNew(join(profile, 'package.json'), JSON.stringify({
    name: 'gooci-portable-web', private: true,
    dependencies: { '@gooci/dsh-app-bundle': 'link:' + relative(profile, join(release, 'gooci-dsh-plugins/packages/gooci-dsh-app-bundle')) },
    dsh: { profile: { bundles: ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app', '@gooci/dsh-app-bundle'] } },
  }, null, 2) + '\n')
  const current = JSON.parse(await readFile(join(profile, 'package.json'), 'utf8'))
  if (!current.dsh?.profile?.bundles?.includes('@gooci/dsh-app-bundle')) throw new Error('Existing web profile does not include the Gooci bundle; explicit migration is required')
  await writeNew(join(profile, 'cordis.patch.yml'), '[]\n')
  return home
}

if (import.meta.main) {
  const release = resolve(dirname(fileURLToPath(import.meta.url)), '..')
  const manifest = JSON.parse(await readFile(join(release, 'manifest.json'), 'utf8'))
  if (process.platform !== manifest.target.platform || process.arch !== manifest.target.arch) throw new Error('Deployment package does not match this operating system or CPU')
  if (process.getuid?.() === 0) throw new Error('Run DSH with an ordinary service account, not root')
  if (!process.env.DSH_HOME) throw new Error('Set DSH_HOME to a persistent data directory outside the release')
  process.env.DSH_HOME = await initializeProfile(release, process.env.DSH_HOME)
  process.env.DSH_TELEMETRY_DISABLED ??= '1'
  const cli = join(release, 'deepseek-harness/apps/cli/lib/bin.js')
  const port = process.env.DSH_PORT ?? '3080'
  if (!/^\d+$/.test(port) || Number(port) > 65535) throw new Error('DSH_PORT must be between 0 and 65535')
  const args = [process.execPath, cli, 'web', '--host', process.env.DSH_HOST ?? '127.0.0.1', '--port', port, '--no-open', ...process.argv.slice(2)]
  process.execve(process.execPath, args, process.env)
}
