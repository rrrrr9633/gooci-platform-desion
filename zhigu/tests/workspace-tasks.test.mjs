import test from 'node:test'
import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { mkdtemp, mkdir, readFile, readdir, rm, symlink, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { build, clean, components, rebuild } from '../scripts/workspace-tasks.mjs'

const exec = promisify(execFile)
const quiet = { log: () => {} }
async function fixture(run) {
  const root = await mkdtemp(join(tmpdir(), 'gooci-workspace-tasks-'))
  try {
    await writeFile(join(root, 'package.json'), JSON.stringify({ name: 'fixture-workspace', private: true, type: 'module', workspaces: ['packages/*'] }))
    await writeFile(join(root, 'pnpm-workspace.yaml'), 'packages:\n  - packages/*\nautoInstallPeers: false\n')
    await mkdir(join(root, 'packages/core'), { recursive: true })
    await writeFile(join(root, 'packages/core/package.json'), JSON.stringify({ name: '@fixture/core', version: '1.0.0', type: 'module', exports: './index.mjs', files: ['index.mjs'] }))
    await writeFile(join(root, 'packages/core/index.mjs'), 'export const value = 42\n')
    await run(root)
  } finally { await rm(root, { recursive: true, force: true }) }
}

test('clean removes only workspace modules and caches; preserves environment, data and symlink targets', async () => fixture(async root => {
  const external = await mkdtemp(join(tmpdir(), 'gooci-external-target-'))
  try {
    await writeFile(join(external, 'keep.txt'), 'external')
    await symlink(external, join(root, 'node_modules'))
    await mkdir(join(root, 'packages/core/node_modules'), { recursive: true })
    await mkdir(join(root, '.cache/node'), { recursive: true })
    await mkdir(join(root, '.artifacts/build'), { recursive: true })
    await writeFile(join(root, '.env.local'), 'KEEP_ENV=1')
    await writeFile(join(root, 'data.sqlite'), 'keep data')
    await writeFile(join(root, 'tsconfig.tsbuildinfo'), 'stale')
    await clean(root, { ...quiet, dryRun: true })
    assert.equal(await readFile(join(root, 'tsconfig.tsbuildinfo'), 'utf8'), 'stale')
    await clean(root, quiet)
    for (const path of ['node_modules', 'packages/core/node_modules', '.cache', '.artifacts/build', 'tsconfig.tsbuildinfo']) await assert.rejects(readFile(join(root, path)), { code: 'ENOENT' })
    assert.equal(await readFile(join(root, '.env.local'), 'utf8'), 'KEEP_ENV=1')
    assert.equal(await readFile(join(root, 'data.sqlite'), 'utf8'), 'keep data')
    assert.equal(await readFile(join(external, 'keep.txt'), 'utf8'), 'external')
  } finally { await rm(external, { recursive: true, force: true }) }
}))

test('unsafe cache parent rejects the complete clean plan before removing dependencies', async () => fixture(async root => {
  const external = await mkdtemp(join(tmpdir(), 'gooci-outside-artifacts-'))
  try {
    await mkdir(join(root, 'node_modules'))
    await writeFile(join(root, 'node_modules/keep'), 'still here')
    await mkdir(join(external, 'build'))
    await symlink(external, join(root, '.artifacts'))
    await assert.rejects(clean(root, quiet), /symlinked parent/)
    assert.equal(await readFile(join(root, 'node_modules/keep'), 'utf8'), 'still here')
  } finally { await rm(external, { recursive: true, force: true }) }
}))

test('cache-only cleanup removes dependency-tool caches while keeping installed modules and build archives', async () => fixture(async root => {
  await mkdir(join(root, 'node_modules/.cache'), { recursive: true })
  await writeFile(join(root, 'node_modules/.cache/stale'), 'old cache')
  await writeFile(join(root, 'node_modules/installed.mjs'), 'export const installed = true')
  await mkdir(join(root, '.artifacts/build'), { recursive: true })
  await writeFile(join(root, '.artifacts/build/keep.tgz'), 'existing archive')
  await clean(root, { ...quiet, mode: 'cache' })
  await assert.rejects(readFile(join(root, 'node_modules/.cache/stale')), { code: 'ENOENT' })
  assert.match(await readFile(join(root, 'node_modules/installed.mjs'), 'utf8'), /installed/)
  assert.equal(await readFile(join(root, '.artifacts/build/keep.tgz'), 'utf8'), 'existing archive')
}))

test('batch build executes dependencies first, packages runtime files, and preserves the last good output on failure', async () => fixture(async root => {
  const core = join(root, 'packages/core')
  await writeFile(join(core, 'package.json'), JSON.stringify({ name: '@fixture/z-core', version: '1.0.0', type: 'module', scripts: { build: 'node build.mjs' }, exports: './dist/index.mjs', files: ['dist'] }))
  await writeFile(join(core, 'build.mjs'), "import{mkdir,copyFile}from'node:fs/promises';await mkdir('dist',{recursive:true});await copyFile('index.mjs','dist/index.mjs')\n")
  const app = join(root, 'packages/app'); await mkdir(app)
  await writeFile(join(app, 'package.json'), JSON.stringify({ name: '@fixture/a-app', version: '1.0.0', type: 'module', scripts: { build: 'node build.mjs' }, dependencies: { '@fixture/z-core': 'workspace:*' }, exports: './dist/index.mjs', files: ['dist'] }))
  await writeFile(join(app, 'build.mjs'), "import{mkdir,readFile,writeFile}from'node:fs/promises';await mkdir('dist',{recursive:true});await writeFile('dist/index.mjs',await readFile('../core/dist/index.mjs'))\n")
  await exec('pnpm', ['install', '--offline', '--ignore-scripts'], { cwd: root })
  assert.deepEqual((await components(root)).map(item => item.manifest.name), ['@fixture/z-core', '@fixture/a-app'])
  const result = await build(root, quiet)
  assert.equal(result.length, 2)
  assert.ok(result.every(item => item.files.includes('dist/index.mjs') && /^[a-f0-9]{64}$/.test(item.sha256)))
  const report = await readFile(join(root, '.artifacts/build/manifest.json'), 'utf8')
  const listing = (await exec('tar', ['-tf', join(root, '.artifacts/build', result[1].archive)])).stdout
  assert.match(listing, /package\/dist\/index.mjs/)
  await writeFile(join(app, 'build.mjs'), 'process.exit(3)\n')
  await assert.rejects(build(root, quiet), /failed/)
  assert.equal(await readFile(join(root, '.artifacts/build/manifest.json'), 'utf8'), report)
  assert.deepEqual((await readdir(join(root, '.artifacts'))).filter(name => name.startsWith('.build-stage-')), [])
}))

test('offline rebuild reinstalls workspace dependencies after cleaning before packing', async () => fixture(async root => {
  await exec('pnpm', ['install', '--lockfile-only', '--offline', '--ignore-scripts'], { cwd: root })
  await mkdir(join(root, 'node_modules'), { recursive: true })
  await writeFile(join(root, 'node_modules/stale'), 'old dependency')
  const result = await rebuild(root, { ...quiet, offline: true })
  assert.equal(result.length, 1)
  await assert.rejects(readFile(join(root, 'node_modules/stale')), { code: 'ENOENT' })
  assert.ok((await readdir(join(root, '.artifacts/build'))).some(name => name.endsWith('.tgz')))
}))
