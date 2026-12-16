import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, readFile, realpath, rm, symlink, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { initializeProfile } from '../scripts/portable/entry.mjs'

test('portable bootstrap initializes an offline profile and preserves existing settings and user data', async () => {
  const base = await realpath(await mkdtemp(join(tmpdir(), 'gooci-portable-')))
  try {
    const release = join(base, 'release'), home = join(base, 'persistent-data')
    const directory = 'gooci-dsh-plugins/packages/gooci-dsh-app-bundle'
    await mkdir(join(release, directory), { recursive: true })
    await writeFile(join(release, 'manifest.json'), JSON.stringify({ packages: [{ name: '@gooci/dsh-app-bundle', directory }] }))
    await initializeProfile(release, home)
    const profile = join(home, 'profiles/web')
    const manifest = JSON.parse(await readFile(join(profile, 'package.json'), 'utf8'))
    assert.deepEqual(manifest.dsh.profile.bundles, ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app', '@gooci/dsh-app-bundle'])
    assert.equal(await realpath(join(profile, 'node_modules/@gooci/dsh-app-bundle')), await realpath(join(release, directory)))
    await writeFile(join(profile, 'cordis.patch.yml'), '- id: test-saved-setting\n')
    await writeFile(join(home, 'user-data'), 'preserve-me')
    await initializeProfile(release, home)
    assert.equal(await readFile(join(profile, 'cordis.patch.yml'), 'utf8'), '- id: test-saved-setting\n')
    assert.equal(await readFile(join(home, 'user-data'), 'utf8'), 'preserve-me')
    await assert.rejects(initializeProfile(release, join(release, 'data')), /outside the release/)
    await symlink(release, join(base, 'alias'), 'dir')
    await assert.rejects(initializeProfile(release, join(base, 'alias', 'data')), /inside the release/)
    const other = join(base, 'another-release')
    await mkdir(join(other, directory), { recursive: true })
    await writeFile(join(other, 'manifest.json'), await readFile(join(release, 'manifest.json')))
    await assert.rejects(initializeProfile(other, home), /another installation/)
    assert.equal(await realpath(join(profile, 'node_modules/@gooci/dsh-app-bundle')), await realpath(join(release, directory)))
  } finally { await rm(base, { recursive: true, force: true }) }
})

test('portable bootstrap rejects dependencies outside the release', async () => {
  const base = await mkdtemp(join(tmpdir(), 'gooci-portable-invalid-'))
  try {
    const release = join(base, 'release')
    await mkdir(release)
    await writeFile(join(release, 'manifest.json'), JSON.stringify({ packages: [{ name: '@gooci/dsh-app-bundle', directory: '../outside' }] }))
    await assert.rejects(initializeProfile(release, join(base, 'data')), /Invalid package directory/)
  } finally { await rm(base, { recursive: true, force: true }) }
})
