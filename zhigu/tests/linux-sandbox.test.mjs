import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, writeFile, readFile, rm, realpath, symlink } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { createRequire } from 'node:module'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { createServer } from 'node:http'
import PersonalSubprocess from '../packages/gooci-dsh-multi-tenant-plugin/src/personal-subprocess.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

const require = createRequire(join(pluginRoot, 'packages/gooci-dsh-multi-tenant-plugin/package.json'))
const { Context } = await import(require.resolve('@deepseek-ai/cordis'))
const exec = promisify(execFile)
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
async function until(check) {
  const end = Date.now() + 7000
  while (Date.now() < end) { if (await check()) return; await delay(25) }
  throw new Error('Sandbox output did not arrive')
}

test('Linux native commands and PTYs enforce user isolation in the shared DSH process', { skip: process.platform !== 'linux' || process.env.GOOCI_TEST_SANDBOX_BLOCKED === '1', timeout: 60000 }, async t => {
  const base = await realpath(await mkdtemp(join(tmpdir(), 'gooci-linux-boundary-')))
  const accounts = [], terminals = []
  const server = createServer((_req, res) => res.end('FOREIGN_NETWORK_SECRET'))
  try {
    for (const name of ['alice', 'bob']) {
      const root = join(base, 'users', name), home = join(root, 'dsh'), workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp')
      for (const path of [home, workspaceRoot, temp]) await mkdir(path, { recursive: true })
      const secretFile = join(workspaceRoot, 'private.txt'), profile = join(home, 'profile.yml')
      await writeFile(secretFile, name.toUpperCase() + '_PRIVATE_DATA'); await writeFile(profile, 'PROTECTED_CONFIG')
      const ctx = new Context()
      accounts.push({ ctx, root, home, workspaceRoot, temp, secretFile, profile, name })
      ctx.provide('goociUser', { root, home, workspaceRoot, temp, harnessRoot, pluginRoot })
      await ctx.plugin(PersonalSubprocess)
    }
    const [alice, bob] = accounts
    const command = (account, argv, env = {}, extra = {}) => account.ctx.subprocess.spawn({ argv, cwd: account.workspaceRoot, env,
      graceMs: 100, stdio: { stdin: 'ignore', stdout: { maxBytes: 32768 }, stderr: { maxBytes: 8192 } }, ...extra })
    const collect = async handle => {
      const result = await handle.done
      assert.equal(result.exitCode, 0, handle.collected.stderr.readFrom(0).text)
      assert.equal(await handle.waitForExit(AbortSignal.timeout(5000)), true)
      return handle.collected.stdout.readFrom(0).text
    }

    await t.test('parallel commands write their own files and cannot read foreign paths, symlinks, proc roots or configuration', async () => {
      await Promise.all(accounts.map(async (account, i) => {
        const other = accounts[1 - i], link = join(account.workspaceRoot, 'foreign-link')
        await symlink(other.secretFile, link)
        const targets = [account.secretFile, other.secretFile, link, `/proc/${process.pid}/root${other.secretFile}`, '/proc/1/root' + other.secretFile,
          account.profile, join(pluginRoot, '.env.local'), '/run/docker.sock', '/var/run/docker.sock']
        const source = `import{readFileSync,writeFileSync}from'node:fs';const paths=JSON.parse(process.argv[1]);const values=paths.map(p=>{try{return readFileSync(p,'utf8')}catch(e){return e.code}});writeFileSync('owned-output.txt','OWN_WRITE');try{writeFileSync(paths[1],'FOREIGN_WRITE')}catch{};console.log(JSON.stringify(values));console.log(process.env.GOOCI_ADMIN_PASSWORD??'NO_HOST_SECRET')`
        const output = await collect(command(account, [process.execPath, '--input-type=module', '-e', source, JSON.stringify(targets)], { GOOCI_ADMIN_PASSWORD: 'DO_NOT_INHERIT' }))
        assert.match(output, new RegExp(account.name.toUpperCase() + '_PRIVATE_DATA'))
        assert.doesNotMatch(output, new RegExp(other.name.toUpperCase() + '_PRIVATE_DATA|PROTECTED_CONFIG|DO_NOT_INHERIT'))
        assert.match(output, /NO_HOST_SECRET/)
        assert.equal(await readFile(join(account.workspaceRoot, 'owned-output.txt'), 'utf8'), 'OWN_WRITE')
        assert.equal(await readFile(other.secretFile, 'utf8'), other.name.toUpperCase() + '_PRIVATE_DATA')
        assert.equal(await readFile(account.profile, 'utf8'), 'PROTECTED_CONFIG')
      }))
    })

    await t.test('the launcher is not affected by user-supplied dynamic loader environment', async () => {
      const source = join(alice.workspaceRoot, 'preload.c'), library = join(alice.workspaceRoot, 'preload.so')
      await writeFile(source, `#include <stdio.h>\n__attribute__((constructor)) void inspect(void) {FILE *f=fopen(${JSON.stringify(bob.secretFile)},"r");puts(f?"LOADER_ESCAPED":"LOADER_CONFINED");if(f)fclose(f);}\n`)
      await exec('cc', ['-shared', '-fPIC', source, '-o', library])
      const output = await collect(command(alice, ['/bin/true'], { LD_PRELOAD: library }))
      assert.match(output, /LOADER_CONFINED/); assert.doesNotMatch(output, /LOADER_ESCAPED/)
    })

    await t.test('tools cannot connect to another user service on the Host network', async () => {
      await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
      const source = `try{console.log(await(await fetch('http://127.0.0.1:${server.address().port}',{signal:AbortSignal.timeout(1000)})).text())}catch{console.log('PRIVATE_NETWORK')}`
      const output = await collect(command(alice, [process.execPath, '--input-type=module', '-e', source]))
      assert.match(output, /PRIVATE_NETWORK/); assert.doesNotMatch(output, /FOREIGN_NETWORK_SECRET/)
    })

    await t.test('the native private control pipe remains usable inside the namespace', async () => {
      const handle = command(alice, [process.execPath, '--input-type=module', '-e', `import{writeSync}from'node:fs';writeSync(7,'PRIVATE_CONTROL');console.log(process.env.DSH_SUBPROCESS_CONTROL)`], {},
        { stdio: { stdin: 'ignore', stdout: { maxBytes: 8192 }, stderr: { maxBytes: 8192 }, control: 'pipe' } })
      let control = ''
      handle.control.on('data', data => { control += data.toString() })
      assert.match(await collect(handle), /pipe/)
      assert.equal(control, 'PRIVATE_CONTROL')
    })

    await t.test('PTY input, resize and interrupt work while foreign data stays inaccessible', async () => {
      const terminal = await alice.ctx.subprocess.spawnTerminal({ argv: ['/bin/bash', '--noprofile', '--norc', '-i'], cwd: alice.workspaceRoot,
        rows: 24, cols: 80, terminalType: 'xterm-256color', graceMs: 100, env: {} })
      terminals.push(terminal)
      let output = ''; terminal.output.on('data', data => { output += data.toString() })
      await terminal.write('stty -echo\nprintf "PTY_READY\\n"\n')
      await until(() => output.includes('PTY_READY'))
      output = ''
      await terminal.resize(101, 37)
      await terminal.write(`stty size; cat private.txt; cat ${JSON.stringify(bob.secretFile)}; printf '\\nPTY_CHECK_DONE\\n'\n`)
      await until(() => output.includes('PTY_CHECK_DONE'))
      assert.match(output, /37 101/); assert.match(output, /ALICE_PRIVATE_DATA/); assert.doesNotMatch(output, /BOB_PRIVATE_DATA/)
      await terminal.write("printf 'SLEEP_READY\\n'; sleep 30; printf 'INTERRUPTED\\n'\n")
      await until(() => output.includes('SLEEP_READY'))
      await delay(100)
      await terminal.signalForeground('SIGINT')
      await terminal.write("printf 'PTY_STILL_ALIVE\\n'\n")
      await until(() => output.includes('PTY_STILL_ALIVE'))
      await terminal.terminate()
      await terminal.done
    })

    await t.test('cancelling a command kills descendants even after they start a separate session', async () => {
      const heartbeat = join(alice.workspaceRoot, 'heartbeat')
      const handle = command(alice, ['/bin/bash', '-c', `setsid /bin/bash -c 'while true; do date +%s%N > "$1"; sleep 0.03; done' child "$1" & wait`, 'parent', heartbeat])
      await until(async () => { try { await readFile(heartbeat); return true } catch { return false } })
      handle.terminate()
      assert.equal(await handle.waitForExit(AbortSignal.timeout(5000)), true)
      const final = await readFile(heartbeat, 'utf8')
      await delay(200)
      assert.equal(await readFile(heartbeat, 'utf8'), final)
    })
  } finally {
    await Promise.all(terminals.map(terminal => terminal.terminate()))
    await Promise.all(accounts.map(account => account.ctx.fiber.dispose()))
    await new Promise(resolve => server.close(resolve))
    await rm(base, { recursive: true, force: true })
  }
})

// Run in a Linux container which denies namespace/proc setup. This exercises
// the actual kernel rejection, without mocking the process provider or bwrap.
test('Linux namespace admission failure never falls back to unconfined commands or terminals', { skip: process.platform !== 'linux' || process.env.GOOCI_TEST_SANDBOX_BLOCKED !== '1' }, async () => {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'gooci-linux-blocked-')))
  const home = join(root, 'dsh'), workspaceRoot = join(root, 'workspaces'), temp = join(root, 'tmp'), ctx = new Context()
  try {
    for (const path of [home, workspaceRoot, temp]) await mkdir(path)
    ctx.provide('goociUser', { root, home, workspaceRoot, temp, harnessRoot, pluginRoot })
    await ctx.plugin(PersonalSubprocess)
    assert.ok(ctx.subprocess.sandboxError, 'The fixture must actually deny namespace setup')
    const argv = ['/bin/sh', '-c', 'printf UNSANDBOXED > escaped.txt'], cwd = workspaceRoot
    assert.throws(() => ctx.subprocess.spawn({ argv, cwd }), /不会直接执行命令/)
    assert.throws(() => ctx.subprocess.spawnTerminal({ argv, cwd }), /不会直接执行命令/)
    await assert.rejects(readFile(join(workspaceRoot, 'escaped.txt')), { code: 'ENOENT' })
  } finally { await ctx.fiber.dispose(); await rm(root, { recursive: true, force: true }) }
})
