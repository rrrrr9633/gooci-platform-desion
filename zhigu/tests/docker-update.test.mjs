import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, cp, writeFile, readFile, readdir, rm, stat, realpath } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createHash } from 'node:crypto'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'

const execute = promisify(execFile)
const script = fileURLToPath(new URL('../scripts/docker/gooci-dsh-docker.sh', import.meta.url))
const newId = `sha256:${'a'.repeat(64)}`
const oldId = `sha256:${'b'.repeat(64)}`
const files = ['gooci-dsh-image.tar.gz', 'gooci-dsh-image.tar.gz.sha256', 'image-id.txt', 'image-tag.txt', 'README.md']

// Run the real update function against real temporary files and a stateful
// Docker CLI double. This does not start or replace a real service.
async function fixture(t, { missingData = false, noContainer = false, foreign = false } = {}) {
  const temp = await realpath(await mkdtemp(join(tmpdir(), 'gooci update ')))
  t.after(() => rm(temp, { recursive: true, force: true }))
  const base = join(temp, 'deployment'), incoming = join(base, 'incoming'), bin = join(temp, 'bin')
  await mkdir(join(base, 'config'), { recursive: true })
  await mkdir(incoming)
  await mkdir(bin)
  if (!missingData) {
    await mkdir(join(base, 'data'))
    await writeFile(join(base, 'data', 'sentinel'), 'existing data')
  }
  await writeFile(join(base, 'config', 'dsh.env'), 'GOOCI_PUBLIC_ORIGIN=http://example.test:3080\n')
  await writeFile(join(base, 'host-port.txt'), '3080\n')
  await cp(script, join(base, 'gooci-dsh-docker.sh'))
  for (const file of files) await writeFile(join(base, file), `old ${file}`)
  const archive = Buffer.from('new test image archive')
  await writeFile(join(incoming, 'gooci-dsh-image.tar.gz'), archive)
  const digest = createHash('sha256').update(archive).digest('hex')
  await writeFile(join(incoming, 'gooci-dsh-image.tar.gz.sha256'), `${digest}  gooci-dsh-image.tar.gz\n`)
  await writeFile(join(incoming, 'image-id.txt'), `${newId}\n`)
  await writeFile(join(incoming, 'image-tag.txt'), 'gooci-dsh:test-new\n')
  await writeFile(join(incoming, 'README.md'), 'new instructions')
  const statePath = join(temp, 'docker-state.json')
  await writeFile(statePath, JSON.stringify({ base, foreign, loaded: false, calls: [],
    container: noContainer ? null : { image: oldId, running: true },
  }))
  await writeFile(join(bin, 'docker'), `#!${process.execPath}
const fs = require('node:fs');
const args = process.argv.slice(2), path = process.env.TEST_DOCKER_STATE;
const state = JSON.parse(fs.readFileSync(path));
state.calls.push(args);
function finish(code = 0, value = '') {
  fs.writeFileSync(path, JSON.stringify(state));
  process.stdout.write(value);
  process.exit(code);
}
if (args[0] === 'container' && args[1] === 'inspect') finish(state.container ? 0 : 1);
if (args[0] === 'load') {
  if (process.env.TEST_LOAD_FAIL) finish(1);
  state.loaded = true; finish();
}
if (args[0] === 'image' && args[1] === 'inspect') {
  if (!state.loaded || args.at(-1) !== '${newId}') finish(1);
  finish(0, args.includes('--format') ? 'amd64' : '{}');
}
if (args[0] === 'inspect') {
  if (!state.container) finish(1);
  const format = args[args.indexOf('--format') + 1];
  if (format.includes('managed-by')) finish(0, state.foreign ? 'other-service' : 'gooci-dsh-docker.sh');
  if (format.includes('deployment')) finish(0, state.base);
  if (format.includes('.Image')) finish(0, state.container.image);
  if (format.includes('.State.Status')) finish(0, state.container.running ? 'running healthy' : 'exited unhealthy');
}
if (args[0] === 'stop') { state.container.running = false; finish(); }
if (args[0] === 'rm') { state.container = null; finish(); }
if (args[0] === 'run' && args.at(-1) === 'native-check') finish(process.env.TEST_NATIVE_FAIL ? 7 : 0);
if (args[0] === 'run' && args.includes('-d')) {
  state.container = { image: args.at(-1), running: !process.env.TEST_HEALTH_FAIL };
  finish(0, 'new-container-id');
}
if (args[0] === 'start') { state.container.running = true; finish(); }
process.stderr.write('Unexpected Docker call: ' + JSON.stringify(args)); finish(99);
`, { mode: 0o755 })
  await writeFile(join(bin, 'sha256sum'), `#!${process.execPath}
const fs = require('node:fs'), crypto = require('node:crypto'), path = process.argv[2];
process.stdout.write(crypto.createHash('sha256').update(fs.readFileSync(path)).digest('hex') + '  ' + path + '\\n');
`, { mode: 0o755 })
  await writeFile(join(bin, 'install'), `#!${process.execPath}
const fs = require('node:fs'), args = process.argv.slice(2);
if (!args.includes('-d') || !args.includes('10001')) process.exit(1);
fs.mkdirSync(args.at(-1), { recursive: true, mode: 0o700 });
`, { mode: 0o755 })
  return { base, incoming,
    state: async () => JSON.parse(await readFile(statePath, 'utf8')),
    run: (env = {}, input = incoming) => execute('/bin/bash', ['-c', 'source "$1"; update_release "$2"',
      'update-test', join(base, 'gooci-dsh-docker.sh'), input], {
      env: { ...process.env, PATH: `${bin}:/usr/bin:/bin`, TEST_DOCKER_STATE: statePath, ...env },
    }),
  }
}

test('update preflights before stopping, replaces the image and preserves config/data/installed script', async t => {
  const f = await fixture(t)
  assert.deepEqual((await readdir(f.incoming)).sort(), [...files].sort())
  const { stdout } = await f.run()
  assert.match(stdout, /更新完成，当前版本：gooci-dsh:test-new/)
  const state = await f.state()
  assert.deepEqual(state.container, { image: newId, running: true })
  const load = state.calls.findIndex(args => args[0] === 'load')
  const native = state.calls.findIndex(args => args.at(-1) === 'native-check')
  const stop = state.calls.findIndex(args => args[0] === 'stop')
  const remove = state.calls.findIndex(args => args[0] === 'rm')
  const run = state.calls.findIndex(args => args[0] === 'run' && args.includes('-d'))
  assert.ok(load < native && native < stop && stop < remove && remove < run)
  const startArgs = state.calls[run]
  assert.ok(startArgs.includes('3080:3080'))
  assert.ok(startArgs.includes(`${f.base}/data:/gooci-dsh/data:Z`))
  assert.ok(startArgs.includes(`${f.base}/config:/run/gooci:ro,Z`))
  for (const file of files) assert.deepEqual(await readFile(join(f.base, file)), await readFile(join(f.incoming, file)))
  assert.deepEqual(await readFile(join(f.base, 'gooci-dsh-docker.sh')), await readFile(script))
  assert.equal(await readFile(join(f.base, 'data', 'sentinel'), 'utf8'), 'existing data')
  assert.equal(await readFile(join(f.base, 'config', 'dsh.env'), 'utf8'), 'GOOCI_PUBLIC_ORIGIN=http://example.test:3080\n')
  assert.ok(!(await readdir(f.base)).some(name => name.startsWith('.update.')))
})

test('incomplete delivery, invalid configuration and foreign containers leave the old service untouched', async t => {
  for (const problem of ['checksum', 'missing-file', 'bad-port', 'bad-id', 'same-directory', 'foreign-container']) {
    await t.test(problem, async t => {
      const f = await fixture(t, { foreign: problem === 'foreign-container' })
      if (problem === 'checksum') await writeFile(join(f.incoming, 'gooci-dsh-image.tar.gz'), 'bad upload')
      if (problem === 'missing-file') await rm(join(f.incoming, 'README.md'))
      if (problem === 'bad-port') await writeFile(join(f.base, 'host-port.txt'), 'invalid')
      if (problem === 'bad-id') await writeFile(join(f.incoming, 'image-id.txt'), 'invalid')
      const errors = { checksum: /SHA-256 不匹配/, 'missing-file': /交付文件缺失/, 'bad-port': /端口无效/,
        'bad-id': /格式无效/, 'same-directory': /独立目录/, 'foreign-container': /不属于本脚本/ }
      await assert.rejects(f.run({}, problem === 'same-directory' ? f.base : f.incoming), error => errors[problem].test(error.stderr))
      const state = await f.state()
      assert.deepEqual(state.container, { image: oldId, running: true })
      assert.ok(!state.calls.some(args => ['load', 'stop', 'rm'].includes(args[0])))
      assert.equal(await readFile(join(f.base, 'image-tag.txt'), 'utf8'), 'old image-tag.txt')
      assert.ok(!(await readdir(f.base)).some(name => name.startsWith('.update.')))
    })
  }
})

test('import or native failures do not stop the old container or replace its delivery files', async t => {
  for (const failure of ['TEST_LOAD_FAIL', 'TEST_NATIVE_FAIL']) {
    const f = await fixture(t)
    await assert.rejects(f.run({ [failure]: '1' }))
    const state = await f.state()
    assert.deepEqual(state.container, { image: oldId, running: true })
    assert.ok(state.calls.some(args => args[0] === 'load'))
    if (failure === 'TEST_NATIVE_FAIL') assert.ok(state.calls.some(args => args.at(-1) === 'native-check'))
    assert.ok(!state.calls.some(args => ['stop', 'rm'].includes(args[0])))
    assert.equal(await readFile(join(f.base, 'image-tag.txt'), 'utf8'), 'old image-tag.txt')
    assert.ok(!(await readdir(f.base)).some(name => name.startsWith('.update.')))
  }
})

test('update recreates a missing data directory and starts when the old container is absent', async t => {
  const f = await fixture(t, { missingData: true, noContainer: true })
  await f.run()
  assert.deepEqual((await f.state()).container, { image: newId, running: true })
  assert.deepEqual(await readdir(join(f.base, 'data')), [])
  assert.equal((await stat(join(f.base, 'data'))).mode & 0o777, 0o700)
})

test('health failure returns an error and preserves the new container for diagnosis without claiming success', async t => {
  const f = await fixture(t)
  await assert.rejects(f.run({ TEST_HEALTH_FAIL: '1' }), error => {
    assert.match(error.stderr, /未通过健康检查/)
    assert.doesNotMatch(error.stdout, /更新完成/)
    return error.code === 1
  })
  assert.deepEqual((await f.state()).container, { image: newId, running: false })
  assert.equal(await readFile(join(f.base, 'data', 'sentinel'), 'utf8'), 'existing data')
})
