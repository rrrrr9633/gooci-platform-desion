// Run after the host build: node --experimental-transform-types --test scripts/classic-isolation.test.mjs
// No production listener, account, model, or existing workspace is used.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomUUID } from 'node:crypto'
import { mkdtemp, writeFile } from 'node:fs/promises'
import { principalKey } from '../packages/bundle/web-app/src/gooci-classic-pool.ts'
import { directoryForEmployees, personalWorkspace } from '../packages/bundle/web-app/src/gooci-personal-workspace.ts'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { classicCli, ClassicPool } from '../packages/bundle/web-app/src/gooci-classic-pool.ts'
import { classicBoundary } from '../packages/bundle/web-app/src/gooci-classic-boundary.ts'
import { createGoociEmployeeSessions } from '../packages/bundle/web-app/src/gooci-employee-sessions.ts'

const WS = createRequire(new URL('../packages/api/gateway/package.json', import.meta.url))('ws')
const app = new URL('../', import.meta.url)
const timeout = ms => new Promise(resolve => setTimeout(resolve, ms))
function check(result, name) {
  assert.equal(result?.ok, true, `${name}: ${result?.error?.code ?? 'no RPC response'} ${result?.error?.message?.slice(0,120) ?? ''}`)
  return result.value
}

test('isolated classic workers, same employee id across enterprises and account rotation', { timeout: 100000 }, async t => {
  delete process.env.DEEPSEEK_API_KEY
  const base = await mkdtemp(join(tmpdir(), 'classic-isolation-'))
  const home = await mkdtemp(join(base, 'h-'))
  const storage = await mkdtemp(join(base, 'w-'))
  const identities = ['a', 'b', 'a'].map(userId => ({ deploymentId:'demo', userId, appCode:'AI_HUB', modules:[] }))
  const grants = new WeakMap()
  const sessions = createGoociEmployeeSessions(async index => identities[Number(index)])
  let routes, render
  const ctx = { webServer: {
    tapIndex(fn) { render = fn; return () => {} },
    installBoundary(next) { routes = next; return () => {} },
  } }
  const server = createServer((req,res) => {
    routes.http(req,res,async () => {
      assert.equal(req.url,'/', 'employee RPC reached the shared fallback')
      res.end(render('<head></head>'))
    }).catch(() => res.destroy())
  })
  server.on('upgrade',(req,socket,head) => {
    socket.on('error',()=>socket.destroy())
    routes.upgrade(req,socket,head).catch(()=>socket.destroy())
  })
  server.listen(0,'127.0.0.1')
  await once(server,'listening')
  const origin=`http://127.0.0.1:${server.address().port}`
  const catalogs = { one: ['custom/gpt-6.3-astra', 'custom/grok-4.7'], two: ['deepseek-official/deepseek-v4-flash'] }
  const calls = []
  const gateway = async (actor, signal, chat) => {
    const { enterpriseId, userId } = actor
    const allowed = catalogs[enterpriseId]
    if (!allowed) return new Response(null, { status: 503 })
    if (!chat) return Response.json({ enterpriseId, routes: allowed })
    const { provider, body: { model, stream, messages } } = chat
    const route = `${provider}/${model}`
    calls.push({ enterpriseId, userId, route, stream, admitted: allowed.includes(route),
      prompt: JSON.stringify(messages).includes('isolationprobe') })
    if (!allowed.includes(route)) return new Response(null, { status: 403 })
    const text = `mockreply${enterpriseId}${userId}`
    const common = { id: 'mock-' + randomUUID(), created: Math.floor(Date.now()/1000), model }
    if (!stream) return Response.json({ ...common, object: 'chat.completion', choices: [
      { index: 0, message: { role: 'assistant', content: text }, finish_reason: 'stop' },
    ] })
    const chunk = (delta, finish_reason = null) => `data: ${JSON.stringify({ ...common,
      object: 'chat.completion.chunk', choices: [{ index: 0, delta, finish_reason }] })}\n\n`
    return new Response(chunk({role:'assistant',content:'mockreply'}) + chunk({content:enterpriseId + userId})
      + chunk({},'stop') + 'data: [DONE]\n\n', { headers: { 'Content-Type':'text/event-stream; charset=utf-8' } })
  }
  // Simulate pre-existing personal overrides without touching an actual employee home.
  const key = principalKey({deploymentId:'demo',enterpriseId:'two',userId:'a'})
  const state = await personalWorkspace(await directoryForEmployees(home), {enterpriseId:'classic-v1',userId:key})
  await writeFile(join(await state.locate([]),'settings.yaml'), JSON.stringify({
    'agent-default-model': {provider:'custom',model:'legacy'},
    'llm-pi-ai': {providers:{custom:{api:'openai-completions',baseURL:'http://127.0.0.1:1',models:[{id:'legacy'}]}}},
  }))
  let pool, close
  function boot() {
    pool = new ClassicPool(classicCli(decodeURIComponent(app.pathname)),home,storage,3,gateway)
    close = classicBoundary(ctx,origin,pool,sessions,async actor => {
      assert.ok(grants.has(actor));return {enterpriseId:grants.get(actor)}
    })
  }
  boot()
  t.after(()=>{ close();server.closeAllConnections();server.close() })
  async function login(index,previous) {
    const {token,employee}=await sessions.establish(String(index),previous?.token)
    grants.set(employee,index===2?'two':'one')
    const cookie = `gooci_employee=${token}`
    const html = await (await fetch(origin,{ headers:{cookie} })).text()
    const page = html.match(/const id="([a-f0-9-]+)"/)?.[1]
    assert.ok(page,'missing login generation')
    assert.ok(html.includes('<meta name="gooci-managed-models" content="true">'), 'missing managed marker on first render')
    const headers={cookie,'x-classic-page':page,origin,'content-type':'application/json'}
    const rpc=async (method,request={},field=method==='session/list'?'_request':'request') => {
      const res=await fetch(`${origin}/api/${method}`,{method:'POST',headers,signal:AbortSignal.timeout(20000),
        body:JSON.stringify({type:'client-request',rpcId:randomUUID(),method,payload:{args:field===null?request:method==='session/modelCatalog'?{}:{[field]:request}}})})
      assert.equal(res.status,200,`${method} HTTP ${res.status}`)
      return (await res.json()).result
    }
    return {token,headers,page,rpc,employee}
  }
  const users=await Promise.all([0,1,2].map(i=>login(i)))
  async function visible(rpc) {
    const catalog = check(await rpc('session/modelCatalog'), 'modelCatalog')
    const routes = catalog.groups.flatMap(g => g.models.map(m => `${g.id}/${m.id}`))
    assert.deepEqual([...catalog.routableProviders].sort(), [...new Set(routes.map(r => r.split('/')[0]))].sort())
    return routes.sort()
  }
  await Promise.all(users.map(async ({rpc}, i) => {
    assert.deepEqual(await visible(rpc), [...catalogs[i===2?'two':'one']].sort())
    const settings = check(await rpc('settings/describe',{},null),'describe')
    assert.equal(settings.hasDocument,false)
    assert.ok(!settings.namespaces.some(n => /^(llm|agent-default-model|credentials)/.test(n.ns)))
    const refs = ['CUSTOM_API_KEY','DEEPSEEK_API_KEY']
    const credentials = async () => check(await rpc('credentials/describe',{refs},null),'credential status')
    assert.deepEqual(await credentials(), {})
    for (const [method,args,code] of [
      ['settings/update',{ns:'llm-pi-ai',patch:{providers:{custom:{models:[{id:'legacy'}]}}}},'settings/rejected'],
      ['settings/replace',{ns:'agent-default-model',section:{provider:'custom',model:'legacy'}},'settings/rejected'],
      ['settings/update',{ns:'credentials-local',patch:{}},'settings/rejected'],
      ['settings/mutate',{ns:'llm-deepseek',ops:[]},'settings/rejected'],
      ['settings/openSettingsDocument',{},'settings/rejected'],
      ['credentials/set',{ref:'CUSTOM_API_KEY',value:'synthetic'},'credential/rejected'],
      ['credentials/unset',{ref:'DEEPSEEK_API_KEY'},'credential/rejected'],
    ]) assert.equal((await rpc(method,args,null)).error?.code,code,method)
    assert.deepEqual(await credentials(), {})
    const ns = 'ui-onboarding'
    const patch = { welcomeNoticeVersion:`synthetic-${i}` }
    const saved = check(await rpc('settings/update',{ns,patch},null),'ordinary setting')
    assert.equal(saved.value.welcomeNoticeVersion,patch.welcomeNoticeVersion)
    assert.deepEqual(await visible(rpc),[...catalogs[i===2?'two':'one']].sort())
  }))
  t.diagnostic('managed settings hidden, credential metadata empty, writes denied, ordinary preferences saved')
  const titles=users.map((_,i)=>`synthetic-note-${i}`)
  const ids=await Promise.all(users.map(async ({rpc},i)=>{
    const {sessionId}=check(await rpc('session/create'),'create')
    assert.ok(sessionId)
    check(await rpc('session/rename',{sessionId,title:titles[i]}),'rename')
    return sessionId
  }))
  assert.equal(new Set(ids).size,3)
  t.diagnostic('3 parallel agent sessions created and titled')
  const bodies = ids.map((_,i)=>`isolationprobe synthetic conversation ${i} sample`)
  const prompt = (i,sessionId=ids[i])=>({sessionId,requestId:randomUUID(),mode:'queue',content:[{type:'text',text:bodies[i]}]})
  const history = sessionId => ({address:{kind:'session',sessionId},throughSeq:1})
  await Promise.all(users.map(async ({rpc},i)=>{
    const own=ids[i]
    const archive=check(await rpc('workspace/archiveSession',{sessionId:own}),'archive')
    assert.deepEqual(archive.archivedSessionIds,[own])
    for(const other of ids.filter(id=>id!==own)) {
      for(const [method,request] of [['session/rename',{sessionId:other,title:'not-owned'}],['session/page',history(other)],
        ['workspace/archiveSession',{sessionId:other}],['session/prompt',prompt(i,other)]]) {
        const result=await rpc(method,request)
        assert.ok(!result.ok && ['session/not-found','workspace/not-found'].includes(result.error.code),`${method}: expected absent, received ${result.error?.code ?? 'success'}`)
      }
    }
    assert.deepEqual(check(await rpc('workspace/unarchiveSession',{sessionId:own}),'unarchive').archivedSessionIds,[])
    check(await rpc('session/page',history(own)),'own page')
  }))
  t.diagnostic('private archive, page, rename and prompt checks passed for all six account pairs')
  // The upload worker posts raw bytes, separately from JSON RPC. Exercise the
  // actual handler and require a positive control for each synthetic employee.
  await Promise.all(users.map(async ({headers},i)=>{
    async function upload(sessionId) {
      const query = new URLSearchParams({sessionId,name:'same-name.txt'})
      const response = await fetch(`${origin}/api/session/uploadFileBinary?${query}`,{
        method:'POST',headers:{...headers,'content-type':'application/octet-stream'},
        body:Buffer.from(`synthetic-attachment-${i}`),signal:AbortSignal.timeout(10000),
      })
      const body = await response.json().catch(()=>null)
      return {status:response.status,ok:response.ok && !!body && body.ok!==false && !body.error,
        code:body?.error?.code ?? body?.code ?? 'no code'}
    }
    const own = await upload(ids[i])
    assert.ok(own.ok,`own attachment failed: HTTP ${own.status} ${own.code}`)
    for(const id of ids.filter(other=>other!==ids[i])) {
      const other=await upload(id)
      assert.ok(!other.ok && ([403,404].includes(other.status)||other.code==='session/not-found'),
        `foreign attachment response: HTTP ${other.status} ${other.code}`)
    }
  }))
  t.diagnostic('same filename, three owner uploads and six rejected cross-account uploads')
  await Promise.all(users.map(async ({rpc},i)=>{
    check(await rpc('session/prompt',prompt(i)),'synthetic prompt (no model credentials)')
  }))
  await Promise.all(users.map(async ({rpc,employee},i) => {
    const enterpriseId = grants.get(employee)
    const query = `mockreply${enterpriseId}${employee.userId}`
    for (let n=0;n<50;n++) {
      const results = JSON.stringify(check(await rpc('session/search',{query}),'reply search'))
      if (results.includes(ids[i])) break
      if (n===49) assert.fail(`missing ${enterpriseId} reply; ${calls.length} mock calls`)
      await timeout(200)
    }
    assert.ok(calls.some(c => c.prompt && c.stream && c.userId === employee.userId && c.enterpriseId === enterpriseId
      && c.route === catalogs[enterpriseId][0]), 'expected streamed enterprise default')
  }))
  assert.ok(calls.every(c => c.admitted))
  t.diagnostic('both enterprise defaults streamed simulated replies to three isolated histories')
  const original = catalogs.one
  const select = model => users[0].rpc('session/selectModel', { sessionId:ids[0], provider:'custom', model })
  assert.equal((await select('legacy')).ok,false)
  catalogs.one = ['custom/grok-4.7']
  const reduced = check(await users[0].rpc('session/modelCatalog'),'reduced catalog')
  assert.equal(reduced.default.model,'grok-4.7')
  assert.deepEqual(await visible(users[1].rpc),catalogs.one)
  assert.equal((await select('gpt-6.3-astra')).ok,false)
  check(await select('grok-4.7'),'select granted')
  for (const unavailable of [[],undefined]) {
    catalogs.one = unavailable
    assert.deepEqual(await visible(users[0].rpc),[])
    assert.equal((await select('grok-4.7')).ok,false)
    assert.deepEqual(await visible(users[2].rpc),catalogs.two)
    catalogs.one = original
    assert.deepEqual(await visible(users[0].rpc),[...original].sort())
    check(await select('gpt-6.3-astra'),'restored authorization')
  }
  t.diagnostic('revocation, no grants, gateway failure and recovery without restarting employees')
  async function ownOnly(user,i) {
    const list=JSON.stringify(check(await user.rpc('session/list'),'list'))
    assert.ok(list.includes(ids[i]),'own session missing')
    for(let j=0;j<3;j++) if(j!==i) assert.ok(!list.includes(ids[j])&&!list.includes(titles[j]))
    let results=''
    for(let n=0;n<15;n++) {
      results=JSON.stringify(check(await user.rpc('session/search',{query:'isolationprobe'}),'search'))
      for(let j=0;j<3;j++) if(j!==i) assert.ok(!results.includes(ids[j])&&!results.includes(titles[j])&&!results.includes(bodies[j]))
      if(results.includes(ids[i])) break
      await timeout(200)
    }
    assert.ok(results.includes(ids[i]),'own prompt not found in search')
  }
  await Promise.all(users.map(ownOnly))
  t.diagnostic('list and search include only the owner')
  await assert.rejects(pool.acquire({deploymentId:'demo',enterpriseId:'two',userId:'d'}),/Busy/)
  const u=users[0]
  const ws=new WS(origin.replace('http:','ws:')+'/api/remote.mux?page='+u.page,{headers:{cookie:u.headers.cookie,origin}})
  t.after(()=>ws.terminate())
  await once(ws,'open',{signal:AbortSignal.timeout(6000)})
  const disconnected=once(ws,'close',{signal:AbortSignal.timeout(8000)})
  const rotated=await login(1,u)
  const status=async headers=>(await fetch(origin+'/api/session/list',{headers})).status
  assert.equal(await status(u.headers),401)
  assert.equal(await status({...rotated.headers,'x-classic-page':u.page}),409)
  await disconnected
  await ownOnly(rotated,1)
  t.diagnostic('capacity, live connection, revoked login, stale page and relogin checked')
  close()
  await timeout(1600)
  boot()
  await Promise.all([0,1,2].map(async i=>{
    const user = await login(i)
    await ownOnly(user,i)
    const settings = check(await user.rpc('settings/describe',{},null),'restored ordinary settings')
    const preference = settings.namespaces.find(n => n.ns === 'ui-onboarding')
    assert.equal(preference?.value?.welcomeNoticeVersion,`synthetic-${i}`)
    assert.deepEqual(await visible(user.rpc),[...catalogs[i===2?'two':'one']].sort())
  }))
  t.diagnostic('fresh processes reopened separate histories and preferences with managed catalogs')
})
