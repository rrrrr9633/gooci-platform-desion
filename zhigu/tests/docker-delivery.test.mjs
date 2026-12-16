import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, cp, rm, mkdir, writeFile, readFile, readdir } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'node:http'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { createHash } from 'node:crypto'
import { gunzipSync } from 'node:zlib'
import { listenHost } from '../scripts/docker/network.mjs'

const execute = promisify(execFile)
const directory = fileURLToPath(new URL('../scripts/docker/', import.meta.url))

test('container address selection binds a concrete interface, never a wildcard', () => {
  const interfaces = { lo: [{ family: 'IPv4', address: '127.0.0.1', internal: true }], eth0: [{ family: 'IPv4', address: '172.17.0.4', internal: false }] }
  assert.equal(listenHost('auto', interfaces), '172.17.0.4')
  assert.equal(listenHost('127.0.0.1', interfaces), '127.0.0.1')
  assert.throws(() => listenHost('0.0.0.0', interfaces), /concrete/)
  assert.throws(() => listenHost('auto', {}), /No concrete/)
})

test('container health probes the internal address with the public Host and rejects invalid responses', async t => {
  const temp = await mkdtemp(join(tmpdir(), 'gooci-docker-health-'))
  t.after(() => rm(temp, { recursive: true, force: true }))
  await cp(join(directory, 'healthcheck.mjs'), join(temp, 'healthcheck.mjs'))
  await cp(join(directory, 'network.mjs'), join(temp, 'gooci-network.mjs'))
  let valid = true, seen = 0
  const server = createServer((request, response) => {
    assert.equal(request.headers.host, 'public.example:13081')
    assert.equal(request.url, '/auth/login-tenants')
    seen++
    response.writeHead(valid ? 200 : 403, { 'content-type': 'application/json' })
    response.end(valid ? '{"items":[]}' : '{"error":"INVALID_HOST"}')
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  t.after(() => new Promise(resolve => server.close(resolve)))
  const run = () => execute(process.execPath, [join(temp, 'healthcheck.mjs')], {
    env: { ...process.env, DSH_HOST: '127.0.0.1', DSH_PORT: String(server.address().port), GOOCI_PUBLIC_ORIGIN: 'http://public.example:13081' },
  })
  await run()
  valid = false
  await assert.rejects(run(), error => error.code === 1)
  assert.equal(seen, 2)
})

test('Docker operations/build scripts parse and help works without Docker', async () => {
  for (const name of ['build.sh', 'gooci-dsh-docker.sh']) await execute('bash', ['-n', join(directory, name)])
  await execute('sh', ['-n', join(directory, 'entrypoint')])
  const { stdout } = await execute('bash', [join(directory, 'gooci-dsh-docker.sh'), 'help'])
  assert.match(stdout, /doctor/)
  assert.match(stdout, /不启用 privileged/)
})

// Exercise host-side packaging with real tar/checksum/export files. Docker is a
// controlled CLI double; these tests do not claim to run an amd64 container.
async function buildFixture(t) {
  const temp = await mkdtemp(join(tmpdir(), 'gooci image export '))
  t.after(() => rm(temp, { recursive: true, force: true }))
  const bin = join(temp, 'bin'), source = join(temp, 'source')
  await mkdir(bin)
  await mkdir(join(source, 'gooci-dsh-linux-x64'), { recursive: true })
  await writeFile(join(source, 'gooci-dsh-linux-x64', 'fixture.txt'), 'portable fixture')
  const archive = join(temp, 'portable.tar.gz')
  await execute('tar', ['-czf', archive, '-C', source, 'gooci-dsh-linux-x64'])
  const checksum = createHash('sha256').update(await readFile(archive)).digest('hex')
  await writeFile(`${archive}.sha256`, `${checksum.toUpperCase()}  portable.tar.gz\n`)
  const log = join(temp, 'docker-calls.jsonl')
  const id = `sha256:${'a'.repeat(64)}`
  const saved = join(temp, 'saved image')
  await mkdir(join(saved, 'blobs', 'sha256'), { recursive: true })
  const config = JSON.stringify({ architecture: 'amd64', os: 'linux', config: {} })
  const configHash = createHash('sha256').update(config).digest('hex')
  const configPath = `blobs/sha256/${configHash}`
  await writeFile(join(saved, configPath), config)
  await writeFile(join(saved, 'manifest.json'), JSON.stringify([{ Config: configPath, RepoTags: ['gooci-dsh:test'], Layers: [] }], null, 2))
  const imageTar = join(temp, 'saved.tar')
  await execute('tar', ['-cf', imageTar, '-C', saved, 'manifest.json', 'blobs'])
  await writeFile(join(bin, 'docker'), `#!${process.execPath}
const fs = require('node:fs');
const args = process.argv.slice(2);
fs.appendFileSync(process.env.TEST_DOCKER_LOG, JSON.stringify(args) + '\\n');
if (args[0] === 'version') {
  if (process.env.TEST_DOCKER_OFFLINE) process.exit(1);
  process.stdout.write('linux\\n');
} else if (args[0] === 'buildx' && ['version', 'build'].includes(args[1])) {
  process.exit(0);
} else if (args[0] === 'image' && args[1] === 'inspect') {
  if (process.env.TEST_DOCKER_AVAILABLE_ID && args.at(-1) !== process.env.TEST_DOCKER_AVAILABLE_ID) process.exit(1);
  const format = args[args.indexOf('--format') + 1];
  process.stdout.write(format.includes('.Architecture') ? (format.includes('.Os') ? (process.env.TEST_IMAGE_PLATFORM || 'linux/amd64') : 'amd64') : '${id}');
} else if (args[0] === 'run') {
  process.exit(process.env.TEST_NATIVE_FAIL ? 7 : 0);
} else if (args[0] === 'save') {
  process.stdout.write(fs.readFileSync(process.env.TEST_DOCKER_SAVE_ARCHIVE));
} else {
  process.stderr.write('Unexpected Docker call: ' + JSON.stringify(args));
  process.exit(99);
}
`, { mode: 0o755 })
  const output = join(temp, 'output files')
  const environment = { ...process.env, PATH: `${bin}:/usr/bin:/bin`, TEST_DOCKER_LOG: log, TEST_DOCKER_SAVE_ARCHIVE: imageTar }
  return {
    archive, output, id, imageTar, configId: `sha256:${configHash}`, environment,
    run: (env = {}) => execute('/bin/bash', [join(directory, 'build.sh'), archive, output, 'gooci-dsh:test'], {
      env: { ...environment, ...env },
    }),
    calls: async () => (await readFile(log, 'utf8').catch(error => {
      if (error.code === 'ENOENT') return ''
      throw error
    })).trim().split('\n').filter(Boolean).map(line => JSON.parse(line)),
  }
}

test('image export supports system Bash and paths with spaces, producing a complete amd64 delivery', async t => {
  const fixture = await buildFixture(t)
  await fixture.run({ BASE_IMAGE: 'registry.example/debian:bookworm-slim', APT_MIRROR: 'http://mirror.example:8080' })
  assert.deepEqual((await readdir(fixture.output)).sort(), [
    'README.md', 'gooci-dsh-image.tar.gz',
    'gooci-dsh-image.tar.gz.sha256', 'image-id.txt', 'image-tag.txt',
  ].sort())
  const imageArchive = await readFile(join(fixture.output, 'gooci-dsh-image.tar.gz'))
  assert.deepEqual(gunzipSync(imageArchive), await readFile(fixture.imageTar))
  const checksum = createHash('sha256').update(imageArchive).digest('hex')
  assert.equal(await readFile(join(fixture.output, 'gooci-dsh-image.tar.gz.sha256'), 'utf8'), `${checksum}  gooci-dsh-image.tar.gz\n`)
  assert.equal(await readFile(join(fixture.output, 'image-id.txt'), 'utf8'), `${fixture.configId}\n${fixture.id}\n`)
  assert.equal((await readFile(join(fixture.output, 'image-tag.txt'), 'utf8')).trim(), 'gooci-dsh:test')
  const calls = await fixture.calls()
  const build = calls.find(args => args[0] === 'buildx' && args[1] === 'build')
  assert.equal(build[build.indexOf('--platform') + 1], 'linux/amd64')
  assert.ok(build.includes('--load'), 'the built image must be available for native-check and docker save')
  assert.ok(build.includes('BASE_IMAGE=registry.example/debian:bookworm-slim'))
  assert.ok(build.includes('APT_MIRROR=http://mirror.example:8080'))
  const run = calls.find(args => args[0] === 'run')
  assert.equal(run[run.indexOf('--platform') + 1], 'linux/amd64')
  assert.equal(run.at(-1), 'native-check')
})

test('deployment resolves classic and containerd IDs while retaining strict version checks and old deliveries', async t => {
  const fixture = await buildFixture(t)
  await fixture.run()
  const deployment = join(fixture.output, '..', 'deployment')
  await mkdir(deployment)
  const operations = join(deployment, 'gooci-dsh-docker.sh')
  await cp(join(directory, 'gooci-dsh-docker.sh'), operations)
  await cp(join(fixture.output, 'image-id.txt'), join(deployment, 'image-id.txt'))
  for (const availableId of [fixture.configId, fixture.id]) {
    const { stdout } = await execute('/bin/bash', ['-c',
      'source "$1"; need_image; printf "%s\\n" "$IMAGE"; matches_image_id "$2"; matches_image_id "$3"; ! matches_image_id "$4"',
      'operations-test', operations, fixture.configId, fixture.id, `sha256:${'f'.repeat(64)}`], {
      env: { ...fixture.environment, TEST_DOCKER_AVAILABLE_ID: availableId },
    })
    assert.equal(stdout.trim(), availableId)
  }
  await writeFile(join(deployment, 'image-id.txt'), `${fixture.id}\n`)
  await execute('/bin/bash', ['-c', 'source "$1"; need_image', 'operations-test', operations], {
    env: { ...fixture.environment, TEST_DOCKER_AVAILABLE_ID: fixture.id },
  })
  await writeFile(join(deployment, 'image-id.txt'), `${fixture.id}\ninvalid\n`)
  await assert.rejects(execute('/bin/bash', ['-c', 'source "$1"; need_image', 'operations-test', operations], {
    env: fixture.environment,
  }), error => /格式无效/.test(error.stderr))
})

test('invalid APT mirror values are rejected before invoking Docker', async t => {
  const fixture = await buildFixture(t)
  for (const origin of ['http://mirror.example/debian', 'http://mirror.example/', 'http://mirror.example|invalid']) {
    await assert.rejects(fixture.run({ APT_MIRROR: origin }), error => /APT_MIRROR must be/.test(error.stderr))
  }
  assert.deepEqual(await fixture.calls(), [])
})

test('corrupted portable archives are rejected before invoking Docker', async t => {
  const fixture = await buildFixture(t)
  await writeFile(fixture.archive, 'corrupted upload')
  await assert.rejects(fixture.run(), error => /SHA-256 mismatch/.test(error.stderr))
  assert.deepEqual(await fixture.calls(), [])
})

test('a stopped Docker engine reports how to start it without exporting files', async t => {
  const fixture = await buildFixture(t)
  await assert.rejects(fixture.run({ TEST_DOCKER_OFFLINE: '1' }), error => /start Docker Desktop/.test(error.stderr))
  assert.ok(!(await fixture.calls()).some(args => args[0] === 'buildx'))
})

test('a wrong-architecture image is rejected before running or exporting it', async t => {
  const fixture = await buildFixture(t)
  await assert.rejects(fixture.run({ TEST_IMAGE_PLATFORM: 'linux/arm64' }), error => /Expected a linux\/amd64 image/.test(error.stderr))
  assert.ok(!(await fixture.calls()).some(args => ['run', 'save'].includes(args[0])))
  assert.deepEqual(await readdir(fixture.output), [])
})

test('failed native checks prevent publishing an image archive', async t => {
  const fixture = await buildFixture(t)
  await assert.rejects(fixture.run({ TEST_NATIVE_FAIL: '1' }), error => error.code === 7)
  assert.ok(!(await fixture.calls()).some(args => args[0] === 'save'))
  assert.deepEqual(await readdir(fixture.output), [])
})
