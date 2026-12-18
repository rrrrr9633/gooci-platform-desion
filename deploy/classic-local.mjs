// Local PostgreSQL installation only. Never put registration material in CLI args or dotenv.
import { randomBytes, randomUUID } from 'node:crypto'
import { spawnSync, spawn } from 'node:child_process'
import { copyFileSync, existsSync, lstatSync, readFileSync, writeFileSync, constants, renameSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import assert from 'node:assert/strict'

process.umask(0o077)
process.chdir(fileURLToPath(new URL('../', import.meta.url)))
const api = 'gooci-local-05b145ca67-api'
const tenant = 'b9267995-16e0-47f6-abad-e8b8c7646ca6'
const origin = 'http://127.0.0.1:20004'
const state = 'ai-hub/.classic-local'
const record = state + '/registration.json'
const jar = 'gooci/backend/target/gooci-console-0.1.0.jar'
const command = process.argv[2]
function run(bin, args, opts = {}) {
  const r = spawnSync(bin, args, { encoding: 'utf8', timeout: 30000, ...opts })
  if (r.status !== 0) throw new Error(`${bin} failed (${r.status ?? 'timeout'}); output suppressed`)
  return r.stdout?.trim()
}
const docker = (...args) => run('docker', args)
const sql = query => docker('exec', 'gooci-local-05b145ca67-db','sh','-c',
  'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -w -h 127.0.0.1 -U "${POSTGRES_USER:-postgres}" -d console_pg -v ON_ERROR_STOP=1 -Atc "$1"','sh',query)
function ports() {
  const r = spawnSync('lsof', ['-nP','-iTCP:20004','-sTCP:LISTEN','-Fp'])
  assert(r.status === 1 && !r.stdout.length && !r.stderr.length, '20004 not confirmed free')
  for (const p of [20000,20001]) assert(docker('port','gooci-local-05b145ca67-web').includes(`127.0.0.1:${p}`))
}
function registration() {
  run('git',['check-ignore','-q',record])
  const stat = lstatSync(state)
  assert(stat.isDirectory() && stat.uid === process.getuid() && !(stat.mode & 0o077))
  if (!existsSync(record)) {
    assert(command === 'publish' && sql(`select count(*) from gooci_console.tm_cloud_deployment where ts_enter_id='${tenant}' or public_origin='${origin}'`) === '0', 'Existing deployment or missing registration; no automatic replacement')
    writeFileSync(record, JSON.stringify({id:randomUUID(), secret:randomBytes(32).toString('hex')}), {flag:'wx', mode:0o600})
  }
  const f = lstatSync(record)
  assert(f.isFile() && f.uid === process.getuid() && !(f.mode & 0o077) && f.nlink === 1)
  let data
  try { data = JSON.parse(readFileSync(record, 'utf8')) } catch { throw new Error('Invalid local registration') }
  assert(/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(data.id) && /^[a-f0-9]{64}$/.test(data.secret))
  return data
}
function bound(id) {
  return sql(`select count(*) from gooci_console.tm_cloud_deployment where ts_enter_id='${tenant}' and deployment_id='${id}' and public_origin='${origin}'`) === '1'
}
async function main() {
  assert(['publish','start','check'].includes(command))
  ports()
  const {id, secret} = registration()
  // Resolve the pinned multi-platform digest to the local architecture's immutable ID.
  const worker = 'node:22-bookworm-slim@sha256:bb1bfa8eeb0ecbb463fc52f1b689d147b73f53cc57ab6cf0d22eb27504e27070'
  const image = docker('image','inspect','--format','{{.Id}}',worker)
  assert(/^sha256:[a-f0-9]{64}$/.test(image), 'Missing trusted employee image: docker pull '+worker)
  docker('run','--rm','--pull=never','--network=none','--read-only','--cap-drop=ALL',
    '--security-opt=no-new-privileges','--pids-limit=128','--memory=512m','--cpus=1',
    '--user',`${process.getuid()}:${process.getgid()}`,'--entrypoint','/bin/sh',image,
    '-ec','test "$(id -u)" != 0; for cmd in mktemp mv cat rm node; do command -v "$cmd" >/dev/null; done')
  const env = {PATH:process.env.PATH, HOME:process.env.HOME, DOCKER_CONFIG:process.env.DOCKER_CONFIG || process.env.HOME+'/.docker', GOOCI_EMPLOYEE_IMAGE_ID:image, GOOCI_LOCAL_DEPLOYMENT_ID:id, GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL:secret}
  const script = 'ai-hub/scripts/classic-local.sh'
  run('bash',[script,'--check'],{env,stdio:'inherit'})
  if (command === 'publish') {
    assert(docker('inspect','--format','{{range .Mounts}}{{if eq .Destination "/app.jar"}}{{.Source}}{{end}}{{end}}',api) === process.cwd()+'/'+jar)
    const prior = sql(`select count(*) from gooci_console.tm_cloud_deployment where ts_enter_id='${tenant}' or public_origin='${origin}'`)
    assert(prior === '0' || bound(id), 'Deployment conflict')
    const config = `GOOCI_DELIVERY_EDITION=local\nGOOCI_LOCAL_HARNESS_ORIGIN=${origin}\nGOOCI_LOCAL_DEPLOYMENT_ID=${id}\nGOOCI_LOCAL_DEPLOYMENT_CREDENTIAL=${secret}\ngooci.classic.local-enterprise-id=${tenant}\n`
    const inject = `set -eu; umask 077; d=/config/gooci-classic; test ! -L "$d"; mkdir -p "$d"; cd "$d"; if test -e application.properties; then cmp -s - application.properties; else set -C; trap 'rm -f incoming' EXIT; dd of=incoming 2>/dev/null; mv incoming application.properties; fi`
    const backup = jar + '.previous-' + Date.now()
    copyFileSync(jar, backup, constants.COPYFILE_EXCL)
    const existing = docker('exec',api,'sh','-c','if test -e /config/gooci-classic/application.properties; then printf yes; else printf no; fi')
    run('docker',['exec','-i',api,'sh','-c',inject],{input:config})
    try {
      run('mvn',['-q','-f','gooci/backend/pom.xml','package'],{timeout:240000,stdio:'inherit'})
      ports()
      docker('restart',api)
      for (let i=0;i<50;i++) {
        await delay(1000)
        if (bound(id)) {
          const r = await fetch('http://127.0.0.1:20000/api/console/tools',{redirect:'manual'}).catch(()=>null)
          if (r && [200,401,403].includes(r.status)) { console.log('API ready; tenant binding confirmed; tools HTTP',r.status); return }
        }
      }
      throw new Error('API readiness or deployment registration failed')
    } catch (err) {
      console.error('Restoring previous GOOCI API release')
      if (existing === 'no') docker('exec',api,'rm','-f','/config/gooci-classic/application.properties')
      renameSync(backup,jar)
      docker('restart',api)
      throw err
    }
  }
  assert(bound(id),'Registration not active')
  if (command === 'start') {
    ports()
    const child = spawn('bash',[script,'--start'],{env,stdio:'inherit'})
    child.on('exit', code => { process.exitCode = code ?? 1 })
    for (const sig of ['SIGTERM','SIGINT']) process.on(sig,()=>child.kill(sig))
  }
}
main().catch(e=>{console.error(e.message); process.exitCode=1})
