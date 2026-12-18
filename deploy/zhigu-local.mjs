// node deploy/zhigu-local.mjs provision | publish | start
import { randomBytes, randomUUID, createHash } from 'node:crypto'
import { parseEnv } from 'node:util'
import { readFileSync, writeFileSync, existsSync, renameSync, lstatSync } from 'node:fs'
import { spawnSync, spawn } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'

process.chdir(fileURLToPath(new URL('..', import.meta.url)))
process.umask(0o077)
const enterpriseId = 'b9267995-16e0-47f6-abad-e8b8c7646ca6'
const employeeId = '90a9c7f3-04ce-45e2-be75-2af3c2f3fbb0'
const name = '延伟测试企业 · YANWEITEST'
const origin = 'http://127.0.0.1:20010'
const source = 'http://127.0.0.1:20000'
const api = 'gooci-local-05b145ca67-api'
const home = process.cwd() + '/zhigu/.local/zhigu-20010'
const file = home + '/workbench.local.json'
const base = parseEnv(readFileSync('zhigu/.env.zhigu-20010.local','utf8'))
const mode = process.argv[2]
const hash = s => createHash('sha256').update(s).digest('hex')
const uuid = s => /^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(s)
function check(ok, label) { if (!ok) throw new Error(label) }
function run(cmd,args,input) {
  const r = spawnSync(cmd,args,{input,encoding:'utf8',timeout:45000})
  check(r.status===0,cmd+' failed')
  return r.stdout.trim()
}
function readPrivate(path) {
  const f = lstatSync(path)
  check(f.uid===process.getuid() && f.isFile() && !(f.mode&0o077) && f.nlink===1,'private file')
  return JSON.parse(readFileSync(path,'utf8'))
}
function save(state) {
  const temp = file+'.'+randomUUID()
  writeFileSync(temp,JSON.stringify(state),{flag:'wx',mode:0o600})
  renameSync(temp,file)
}
function ports() {
  const web = run('docker',['port','gooci-local-05b145ca67-web'])
  for(const port of [20000,20001]) check(web.includes('127.0.0.1:'+port),'workbench port')
  // 智谷独立运行；工作台交接只依赖工作台，不检查另一个 AI 的进程。
}
async function provision(state) {
  const admin = parseEnv(readFileSync('zhigu/.env.zhigu-20010.admin.local','utf8'))
  check(admin.GOOCI_ADMIN_PASSWORD,'admin settings')
  let cookie
  async function request(path,body) {
    const res = await fetch(origin+path,{method:body?'POST':'GET',redirect:'error',signal:AbortSignal.timeout(15000),
      headers:{origin,'content-type':'application/json',...(cookie?{cookie}:{})},body:body?JSON.stringify(body):undefined})
    check(res.ok,path.split('?')[0]+' HTTP '+res.status)
    if(path==='/auth/login') cookie=res.headers.getSetCookie()[0].split(';')[0]
    return res.status===204?null:res.json()
  }
  const account=await request('/auth/login',{username:admin.GOOCI_ADMIN_USERNAME??'admin',password:admin.GOOCI_ADMIN_PASSWORD})
  check(cookie && account.user?.role==='superadmin','admin login')
  try {
    const tenants=(await request('/gooci/rbac/platform')).tenants.filter(t=>t.name===name)
    if(!state.tenantId){
      check(!tenants.length,'tenant name in use')
      state.tenantId=(await request('/gooci/rbac/commands/tenant.create',{name})).tenantId
      check(uuid(state.tenantId),'tenant creation'); save(state)
    } else check(tenants.length===1 && tenants[0].tenantId===state.tenantId && !tenants[0].disabled,'tenant ownership')
    const {tenantId}=state
    const view=()=>request('/gooci/rbac/tenant?tenantId='+tenantId)
    const username='wb-'+employeeId.replaceAll('-','').slice(0,24)
    if(!state.userId){
      check(!(await view()).members.length,'tenant not empty')
      const member=await request('/gooci/rbac/commands/member.create',{tenantId,username,password:randomBytes(36).toString('base64url'),roles:[tenantId+':member']})
      check(uuid(member.userId) && member.tenantId===tenantId,'member creation')
      state.userId=member.userId;save(state)
    }
    const member=(await view()).members.find(m=>m.userId===state.userId)
    check(member && member.username===username && !member.disabled && !member.accountDisabled && !member.accountProtected && member.roles.length===1 && member.roles[0]===tenantId+':member','member role')
    console.log('YANWEITEST: verified tenant and ordinary membership')
  } finally { await request('/auth/logout',{}).catch(()=>{}) }
}
async function main(){
  check(base.DSH_HOME===home && base.GOOCI_PUBLIC_ORIGIN===origin && base.GOOCI_ZHIGU_PUBLIC_ORIGIN===origin && base.GOOCI_ZHIGU_WORKBENCH_ORIGIN===source,'origin or home')
  run('git',['check-ignore','-q','zhigu/.local/zhigu-20010/workbench.local.json'])
  ports()
  const s=existsSync(file)?readPrivate(file):{enterpriseId,employeeId,deploymentId:randomUUID(),secret:randomBytes(32).toString('hex')}
  check(s.enterpriseId===enterpriseId && s.employeeId===employeeId && uuid(s.deploymentId) && /^[a-f0-9]{64}$/.test(s.secret),'registration')
  if(mode==='provision') return provision(s)
  const {tenantId,userId,deploymentId}=s
  check(uuid(tenantId)&&uuid(userId),'provision first')
  if(mode==='publish') {
    const c=readPrivate('ai-hub/.classic-local/registration.json')
    check(uuid(c.id)&&c.id!==deploymentId && c.secret!==s.secret,'independent deployment')
    const rows=[{enterpriseId,deploymentId,publicOrigin:origin}]
    const hashes={[c.id]:hash(c.secret),[deploymentId]:hash(s.secret)}
    const text=`GOOCI_ZHIGU_DEPLOYMENTS=${JSON.stringify(rows)}\nGOOCI_CLOUD_DEPLOYMENT_CREDENTIAL_HASHES=${JSON.stringify(hashes)}\n`
    run('docker',['exec','-i',api,'sh','-c',`set -eu; umask 077; test -s /config/gooci-classic/application.properties; mkdir -p /config/gooci-zhigu; cd /config/gooci-zhigu; if test -e application.properties; then cmp -s - application.properties; else set -C; dd of=incoming 2>/dev/null; mv incoming application.properties; fi`],text)
    // The browser opens the published UI; server-to-server calls stay on the compose network.
    const yanwei = 'gooci.yanwei-base-url=http://127.0.0.1:20002\ngooci.yanwei-api-url=http://yanwei-api:20003\n'
    run('docker',['exec','-i',api,'sh','-c',`set -eu; umask 077; mkdir -p /config/gooci-yanwei; cd /config/gooci-yanwei; if test -e application.properties; then cmp -s - application.properties; else set -C; dd of=incoming 2>/dev/null; mv incoming application.properties; fi`],yanwei)
    run('docker',['restart',api]);return
  }
  check(mode==='start' || mode==='check','mode')
  if (mode === 'start') {
    const p=spawnSync('lsof',['-nP','-iTCP:20010','-sTCP:LISTEN','-Fp'])
    check(p.status===1 && !p.stdout.length && !p.stderr.length,'port busy')
  }
  const env={...base,PATH:process.env.PATH,HOME:home,TMPDIR:home+'/tmp',GOOCI_ZHIGU_ENTERPRISE_ID:enterpriseId,GOOCI_ZHIGU_TENANT_ID:tenantId,GOOCI_ZHIGU_DEPLOYMENT_ID:deploymentId,GOOCI_ZHIGU_DEPLOYMENT_CREDENTIAL:s.secret,GOOCI_ZHIGU_EMPLOYEE_BINDINGS:JSON.stringify([{enterpriseId,tenantId,employeeId,userId}])}
  // 使用正式工程内的 CLI 宿主，显式指定智谷 web profile。禁止误载参考工程、裸壳或其他客户的扩展。
  const { createRequire } = await import('node:module')
  const { realpathSync } = await import('node:fs')
  const { dshBin, pluginRoot } = await import('../zhigu/scripts/profile.mjs')
  const dir = home + '/profiles/web'
  check(realpathSync(dir) === dir, 'unexpected Zhigu profile')
  const profile = createRequire(dir + '/package.json')
  const patch = readFileSync(dir + '/cordis.patch.yml', 'utf8')
  // CLI 把 bundle 安装在 web 的依赖清单中，patch 只保存本地适配器和覆盖项。
  check(/^\s*-\s+id:\s*zhigu-(?:local-)?web-profile\s*$/m.test(patch), 'missing Zhigu profile adapter')
  for (const suffix of ['app-bundle','auth-plugin','multi-tenant-plugin','ui-plugin','apps-plugin','dashboard-plugin']) {
    const entry = realpathSync(profile.resolve('@gooci/dsh-' + suffix))
    check(entry.startsWith(realpathSync(pluginRoot) + '/packages/gooci-dsh-' + suffix + '/'), 'unexpected Zhigu plugin: ' + suffix)
  }
  if (mode === 'check') return console.log('Zhigu: local web profile and six product packages verified')
  const child=spawn(process.execPath,[dshBin,'web','--host','127.0.0.1','--port','20010','--no-open'],{env,cwd:home,stdio:'ignore'})
  child.on('exit',code=>{process.exitCode=code??1})
  process.on('SIGTERM',()=>child.kill('SIGTERM'))
  await delay(1200);console.log('Zhigu pid',child.pid)
}
main().catch(e=>{console.error(e.message.slice(0,90));process.exitCode=1})
