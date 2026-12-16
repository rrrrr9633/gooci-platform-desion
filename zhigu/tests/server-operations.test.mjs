import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, writeFile, readFile, readdir, rm, chmod } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { createHash } from 'node:crypto'
import { createServer } from 'node:http'

const execute = promisify(execFile)
const script = fileURLToPath(new URL('../scripts/server/gooci-dsh.sh', import.meta.url))
const linux = { skip: process.platform !== 'linux' ? 'Run on Linux with GNU utilities; no live service is touched.' : false }
const quote = value => "'" + value.replaceAll("'", "'\\''") + "'"

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), 'gooci-server-ops-'))
  t.after(() => rm(root, { recursive: true, force: true }))
  const base = join(root, 'gooci-dsh'), state = join(root, 'systemd')
  await mkdir(state)
  for (const name of ['data', 'backups', 'failures', 'service-home']) await mkdir(join(base, name), { recursive: true })
  await writeFile(join(state, 'active'), '')
  await writeFile(join(base, 'data/state'), 'original-data')
  await writeFile(join(base, 'dsh.env'), `DSH_HOME=${base}/data\nDSH_HOST=0.0.0.0\nDSH_PORT=3081\nGOOCI_PUBLIC_ORIGIN=http://192.0.2.10:3081\nGOOCI_ADMIN_PASSWORD='test-only-$literal'\n`)
  const unit = join(root, 'gooci-dsh.service')
  await writeFile(unit, '# Managed by gooci-dsh.sh\n')
  const trace = join(root, 'commands')
  const harness = `
source ${quote(script)}
BASE=${quote(base)}
UNIT=${quote(unit)}
ARCH=x64
ACCOUNT=$(id -un)
paths
host_check() { return 0; }
lock() { return 0; }
as_service() { "$@"; }
systemctl() {
  printf '%s\\n' "$*" >>${quote(trace)}
  case "$1" in
    is-active) [[ -f ${quote(join(state, 'active'))} ]] ;;
    start) touch ${quote(join(state, 'active'))} ;;
    stop) rm -f ${quote(join(state, 'active'))} ;;
    is-enabled) return 1 ;;
    reset-failed|daemon-reload|enable|disable) return 0 ;;
    *) return 1 ;;
  esac
}
health() { [[ -f ${quote(join(state, 'active'))} ]]; }
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
`
  async function runtime(parent, version, check = 'exit 0') {
    const release = join(parent, 'gooci-dsh-linux-x64')
    for (const dir of ['runtime/bin', 'bin']) await mkdir(join(release, dir), { recursive: true })
    const files = {
      'runtime/bin/node': `#!/bin/sh\nexec ${quote(process.execPath)} "$@"\n`,
      'bin/check': `#!/bin/sh\n${check}\n`,
      'bin/start': '#!/bin/sh\nexit 0\n',
      'manifest.json': JSON.stringify({ target: { platform: 'linux', arch: 'x64' } }),
      version,
    }
    for (const [name, text] of Object.entries(files)) {
      await writeFile(join(release, name), text)
      if (name.includes('bin/')) await chmod(join(release, name), 0o755)
    }
    return release
  }
  await runtime(base, 'old')
  return {
    root, base, trace, state, harness,
    async run(code) {
      try { return { ...(await execute('bash', ['-c', harness + '\n' + code], { env: { ...process.env, GOOCI_OPS_TEST_BASE: base }, maxBuffer: 1024 * 1024 })), code: 0 } }
      catch (error) { return { stdout: error.stdout, stderr: error.stderr, code: error.code } }
    },
    async archive(name, check) {
      const source = join(root, name)
      await runtime(source, name, check)
      const archive = join(root, name + '.tar.gz')
      await execute('tar', ['-czf', archive, '-C', source, 'gooci-dsh-linux-x64'])
      const hash = createHash('sha256').update(await readFile(archive)).digest('hex')
      await writeFile(archive + '.sha256', `${hash}  ${name}.tar.gz\n`)
      return archive
    },
  }
}

test('server manager shell syntax and help do not require a server or root', async () => {
  await execute('bash', ['-n', script])
  const { stdout } = await execute('bash', [script, 'help'])
  assert.match(stdout, /CentOS 7.9/)
  assert.match(stdout, /rollback ID --restore-data/)
})

test('successful deployment keeps data/config and snapshots the previous runtime', linux, async t => {
  const f = await fixture(t), archive = await f.archive('new')
  const config = await readFile(join(f.base, 'dsh.env'), 'utf8')
  const result = await f.run(`deploy ${quote(archive)}`)
  assert.equal(result.code, 0, result.stderr + result.stdout)
  assert.equal(await readFile(join(f.base, 'gooci-dsh-linux-x64/version'), 'utf8'), 'new')
  assert.equal(await readFile(join(f.base, 'data/state'), 'utf8'), 'original-data')
  assert.equal(await readFile(join(f.base, 'dsh.env'), 'utf8'), config)
  const [id] = await readdir(join(f.base, 'backups'))
  assert.equal(await readFile(join(f.base, 'backups', id, 'gooci-dsh-linux-x64/version'), 'utf8'), 'old')
  assert.equal(await readFile(join(f.base, 'backups', id, 'data/state'), 'utf8'), 'original-data')
  assert.ok((await readdir(f.base)).every(name => !name.startsWith('.stage-') && name !== '.transaction'))
})

test('checksum mismatch fails before stopping the live service', linux, async t => {
  const f = await fixture(t), archive = await f.archive('corrupt')
  await writeFile(archive + '.sha256', '0'.repeat(64) + '  corrupt.tar.gz\n')
  const result = await f.run(`deploy ${quote(archive)}`)
  assert.notEqual(result.code, 0)
  assert.match(result.stderr, /SHA-256 mismatch/)
  await assert.rejects(readFile(f.trace), { code: 'ENOENT' })
  assert.equal(await readFile(join(f.base, 'gooci-dsh-linux-x64/version'), 'utf8'), 'old')
})

test('failed native check after replacement restores program, complete data and running state', linux, async t => {
  const f = await fixture(t)
  const archive = await f.archive('broken', 'printf migrated >"$GOOCI_OPS_TEST_BASE/data/state"\nexit 1')
  const result = await f.run(`deploy ${quote(archive)}`)
  assert.notEqual(result.code, 0)
  assert.equal(await readFile(join(f.base, 'gooci-dsh-linux-x64/version'), 'utf8'), 'old')
  assert.equal(await readFile(join(f.base, 'data/state'), 'utf8'), 'original-data')
  assert.equal(await readFile(join(f.state, 'active'), 'utf8'), '')
  assert.ok((await readdir(join(f.base, 'failures'))).length > 0)
  assert.ok(!(await readdir(f.base)).includes('.transaction'))
})

test('rollback restores the paired old data and keeps a backup of the newer data', linux, async t => {
  const f = await fixture(t), archive = await f.archive('new')
  let result = await f.run(`deploy ${quote(archive)}`)
  assert.equal(result.code, 0, result.stderr)
  const [oldId] = await readdir(join(f.base, 'backups'))
  await writeFile(join(f.base, 'data/state'), 'new-user-data')
  result = await f.run(`rollback ${quote(oldId)} --restore-data`)
  assert.equal(result.code, 0, result.stderr + result.stdout)
  assert.equal(await readFile(join(f.base, 'data/state'), 'utf8'), 'original-data')
  assert.equal(await readFile(join(f.base, 'gooci-dsh-linux-x64/version'), 'utf8'), 'old')
  const newId = (await readdir(join(f.base, 'backups'))).find(id => id !== oldId)
  assert.equal(await readFile(join(f.base, 'backups', newId, 'data/state'), 'utf8'), 'new-user-data')
})

test('backup resumes only a service that was already running', linux, async t => {
  const f = await fixture(t)
  await rm(join(f.state, 'active'))
  const result = await f.run('backup')
  assert.equal(result.code, 0, result.stderr)
  await assert.rejects(readFile(join(f.state, 'active')), { code: 'ENOENT' })
  assert.ok(!(await readFile(f.trace, 'utf8')).includes('start '))
})

test('recover handles an interrupted replacement with missing data/config', linux, async t => {
  const f = await fixture(t)
  let result = await f.run('backup')
  assert.equal(result.code, 0, result.stderr)
  const [id] = await readdir(join(f.base, 'backups'))
  await writeFile(join(f.base, '.transaction'), join(f.base, 'backups', id) + '\n')
  await rm(join(f.base, 'data'), { recursive: true })
  await rm(join(f.base, 'dsh.env'))
  await rm(join(f.state, 'active'))
  result = await f.run('recover')
  assert.equal(result.code, 0, result.stderr + result.stdout)
  assert.equal(await readFile(join(f.base, 'data/state'), 'utf8'), 'original-data')
  assert.equal(await readFile(join(f.state, 'active'), 'utf8'), '')
  assert.ok(!(await readdir(f.base)).includes('.transaction'))
})

test('standard CentOS 7 host is rejected before any service or file mutation', linux, async t => {
  const f = await fixture(t), archive = await f.archive('new')
  // Reload the actual preflight function, then substitute only OS observations.
  const result = await f.run(`
eval "$(sed -n '/^host_check() {/,/^}/p' ${quote(script)})"
uname() { case "$1" in -r) printf '3.10.0-1160.el7.x86_64\\n';; -m) printf 'x86_64\\n';; *) printf 'Linux\\n';; esac; }
getconf() { printf 'glibc 2.17\\n'; }
deploy ${quote(archive)}
`)
  assert.notEqual(result.code, 0)
  assert.match(result.stdout, /glibc 2.17/)
  assert.match(result.stdout, /内核 >= 4.18/)
  await assert.rejects(readFile(f.trace), { code: 'ENOENT' })
  assert.deepEqual(await readdir(join(f.base, 'backups')), [])
})

test('native service health uses the configured public Host when probing a local address', linux, async t => {
  const f = await fixture(t)
  let calls = 0
  const server = createServer((request, response) => {
    assert.equal(request.headers.host, '192.0.2.10:3081')
    calls++
    response.end('{"items":[]}')
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  t.after(() => new Promise(resolve => server.close(resolve)))
  const path = join(f.base, 'dsh.env')
  await writeFile(path, (await readFile(path, 'utf8')).replace('DSH_PORT=3081', `DSH_PORT=${server.address().port}`))
  const result = await f.run(`eval "$(sed -n '/^health() {/,/^}/p' ${quote(script)})"\nhealth 3`)
  assert.equal(result.code, 0, result.stdout + result.stderr)
  assert.equal(calls, 3)
})

test('archive validator rejects traversal and escaping symbolic links', linux, async t => {
  const f = await fixture(t)
  for (const kind of ['traversal', 'symlink']) {
    const archive = join(f.root, kind + '.tar.gz')
    await execute('python3', ['-c', `
import tarfile, io, sys
with tarfile.open(sys.argv[1], 'w:gz') as t:
    m = tarfile.TarInfo('gooci-dsh-linux-x64/../../outside' if sys.argv[2] == 'traversal' else 'gooci-dsh-linux-x64/escape')
    if sys.argv[2] == 'symlink':
        m.type = tarfile.SYMTYPE; m.linkname = '../../outside'; t.addfile(m)
    else:
        m.size = 1; t.addfile(m, io.BytesIO(b'x'))
`, archive, kind])
    const hash = createHash('sha256').update(await readFile(archive)).digest('hex')
    await writeFile(archive + '.sha256', hash + '\n')
    const result = await f.run(`deploy ${quote(archive)}`)
    assert.notEqual(result.code, 0)
    assert.match(result.stderr, /Unsafe|escapes/)
  }
  await assert.rejects(readFile(f.trace), { code: 'ENOENT' })
})
