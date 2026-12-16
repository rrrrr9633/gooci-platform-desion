import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, writeFile, rm, realpath } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { createRequire } from 'node:module'
import PersonalSubprocess from '../packages/gooci-dsh-multi-tenant-plugin/src/personal-subprocess.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

const require = createRequire(join(pluginRoot, 'packages/gooci-dsh-multi-tenant-plugin/package.json'))
const { Context } = await import(require.resolve('@deepseek-ai/cordis'))

test('native tool subprocesses cannot read another account, inherit Host secrets or rewrite their profile', { skip: !['darwin', 'linux'].includes(process.platform) }, async () => {
  const fixture = await realpath(await mkdtemp(join(tmpdir(), 'gooci-tool-boundary-')))
  const root = join(fixture, 'alice'), home = join(root, 'dsh'), workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp')
  const ctx = new Context()
  try {
    for (const path of [home, workspaceRoot, temp]) await mkdir(path, { recursive: true })
    const own = join(workspaceRoot, 'own.txt'), foreign = join(fixture, 'bob-secret.txt'), profile = join(home, 'profile.yml')
    await writeFile(own, 'OWN_FILE'); await writeFile(foreign, 'FOREIGN_SECRET'); await writeFile(profile, 'protected')
    ctx.provide('goociUser', { root, home, workspaceRoot, temp, harnessRoot, pluginRoot })
    await ctx.plugin(PersonalSubprocess)
    const source = `import{readFileSync,writeFileSync}from'node:fs';for(const p of process.argv.slice(1,3)){try{console.log(readFileSync(p,'utf8'))}catch(e){console.log(e.code)}};try{writeFileSync(process.argv[3],'changed');console.log('PROFILE_WRITABLE')}catch(e){console.log(e.code)};console.log(process.env.GOOCI_ADMIN_PASSWORD??'NO_HOST_SECRET')`
    const handle = ctx.subprocess.spawn({ argv: [process.execPath, '--input-type=module', '-e', source, own, foreign, profile], cwd: workspaceRoot,
      env: { GOOCI_ADMIN_PASSWORD: 'MUST_NOT_PASS' }, graceMs: 1000, stdio: { stdin: 'ignore', stdout: { maxBytes: 8192 }, stderr: { maxBytes: 8192 } } })
    const result = await handle.done
    const output = handle.collected.stdout.readFrom(0).text
    assert.equal(result.exitCode, 0, handle.collected.stderr.readFrom(0).text)
    assert.match(output, /OWN_FILE/); assert.match(output, /EPERM|EACCES|ENOENT/); assert.match(output, /NO_HOST_SECRET/)
    assert.doesNotMatch(output, /FOREIGN_SECRET|PROFILE_WRITABLE|MUST_NOT_PASS/)
    assert.throws(() => ctx.subprocess.spawn({ argv: ['/bin/echo'], cwd: fixture }), /个人工作目录/)
  } finally { await ctx.fiber.dispose(); await rm(fixture, { recursive: true, force: true }) }
})
