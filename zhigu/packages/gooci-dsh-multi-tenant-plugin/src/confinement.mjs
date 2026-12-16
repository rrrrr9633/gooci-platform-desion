import { realpath, access } from 'node:fs/promises'
import { dirname, join } from 'node:path'

/** Mandatory file confinement for the complete DSH process tree on this host. */
export async function confinedCommand({ root, harnessRoot, pluginRoot, bin, args }) {
  if (process.platform !== 'darwin') throw new Error('This runtime provider requires macOS sandbox-exec; another OS needs a container runtime adapter implementation')
  await access('/usr/bin/sandbox-exec')
  const readRoots = [root, '/System', '/usr', '/bin', '/sbin', '/Library', '/dev', '/private/etc', '/opt/homebrew', dirname(dirname(process.execPath)),
    ...['apps', 'packages', 'vendor', 'node_modules', 'native'].map(name => join(harnessRoot, name)),
    ...['packages', 'libs', 'node_modules'].map(name => join(pluginRoot, name))]
  const canonical = []
  for (const path of readRoots) {
    try { canonical.push(await realpath(path)) }
    catch (error) { if (error.code !== 'ENOENT') throw error }
  }
  const quote = JSON.stringify
  // realpath/getcwd and Node package resolution inspect ancestor directories.
  // Literal directory grants do not grant reads of files beneath them.
  const ancestors = new Set()
  for (const path of canonical) {
    let parent = dirname(path)
    while (!ancestors.has(parent)) { ancestors.add(parent); if (parent === '/') break; parent = dirname(parent) }
  }
  const policy = `(version 1)
(allow default)
(deny file-read-data (require-all ${[...ancestors, join(harnessRoot, 'package.json'), join(pluginRoot, 'package.json')].map(path => `(require-not (literal ${quote(path)}))`).join(' ')} ${canonical.map(path => `(require-not (subpath ${quote(path)}))`).join(' ')}))
(deny file-write* (require-all (require-not (subpath ${quote(root)})) (require-not (literal "/dev/null"))))
(deny file-write* (literal ${quote(join(root, 'dsh/profiles/package.json'))}) (literal ${quote(join(root, 'dsh/profiles/web/package.json'))}) (subpath ${quote(join(root, 'dsh/profiles/web/node_modules'))}))
(deny file-write-unlink (literal ${quote(join(root, 'dsh'))}))
(deny process-info* (target others))
(deny signal (require-not (target same-sandbox)))
`
  return { command: '/usr/bin/sandbox-exec', args: ['-p', policy, process.execPath, bin, ...args] }
}
