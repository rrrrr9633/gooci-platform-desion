import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, writeFile, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { PersonalRuntimes } from '../packages/gooci-dsh-multi-tenant-plugin/src/runtimes.mjs'
import { confinedCommand } from '../packages/gooci-dsh-multi-tenant-plugin/src/confinement.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('personal DSH starts below an unreadable ancestor package.json and repairs old profiles without resetting workspaces', { timeout: 60000 }, async () => {
  const outer = await mkdtemp(join(tmpdir(), 'gooci-ancestor-package-'))
  const parentManifest = join(outer, 'package.json')
  const principal = { userId: randomUUID(), tenantId: randomUUID(), role: 'superadmin' }
  const config = { root: join(outer, 'users'), harnessRoot }
  let manager = new PersonalRuntimes(config)
  try {
    await writeFile(parentManifest, JSON.stringify({ private: true, name: 'ancestor-outside-personal-sandbox' }))
    const runtime = await manager.get(principal)
    const html = await fetch(runtime.origin + '/', { headers: { cookie: runtime.cookie } })
    assert.equal(html.status, 200)
    assert.match(await html.text(), /__DSH_BOOT__/)
    const initialize = async instance => {
      const response = await fetch(instance.origin + '/api/workspace/initializeDefault', { method: 'POST', headers: { cookie: instance.cookie, origin: instance.origin, 'content-type': 'application/json' }, body: JSON.stringify({ type: 'client-request', rpcId: randomUUID(), method: 'workspace/initializeDefault', payload: { args: {} } }) })
      const body = await response.json()
      assert.equal(body.result.ok, true, JSON.stringify(body))
      return body.result.value.workspace.workspaceId
    }
    const workspaceId = await initialize(runtime)
    const boundary = join(runtime.home, 'profiles/package.json')
    assert.deepEqual(JSON.parse(await readFile(boundary, 'utf8')), { private: true, type: 'module' })
    // The fix must not grant reads of the OS user's ancestor package.json.
    const command = await confinedCommand({ root: runtime.root, harnessRoot, pluginRoot, bin: '--input-type=module', args: ['-e', "import {readFileSync,writeFileSync} from 'node:fs';try{readFileSync(process.argv[1]);console.log('ANCESTOR_READ_ALLOWED')}catch(e){console.log('ANCESTOR_READ_'+e.code)};try{writeFileSync(process.argv[2],'{}');console.log('BOUNDARY_WRITE_ALLOWED')}catch(e){console.log('BOUNDARY_WRITE_'+e.code)}", parentManifest, boundary] })
    const probe = spawnSync(command.command, command.args, { cwd: runtime.workspaceRoot, encoding: 'utf8' })
    assert.equal(probe.status, 0, probe.stderr)
    assert.match(probe.stdout, /ANCESTOR_READ_EPERM/)
    assert.match(probe.stdout, /BOUNDARY_WRITE_EPERM/)
    await manager.close()
    // A failed profile created by the previous version has no boundary file.
    await rm(boundary)
    manager = new PersonalRuntimes(config)
    const returning = await manager.get(principal)
    assert.equal(await initialize(returning), workspaceId)
    assert.deepEqual(JSON.parse(await readFile(boundary, 'utf8')), { private: true, type: 'module' })
  } finally { await manager.close(); await rm(outer, { recursive: true, force: true }) }
})
