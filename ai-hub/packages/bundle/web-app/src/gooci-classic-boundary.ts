import { AsyncLocalStorage } from 'node:async_hooks'
import { randomUUID } from 'node:crypto'
import type { IncomingMessage, ServerResponse } from 'node:http'
import type { Duplex } from 'node:stream'
import type { Context } from '@deepseek-ai/cordis'
import { goociEmployeeCookie } from './gooci-employee-route.ts'
import type { createGoociEmployeeSessions, GoociEmployee } from './gooci-employee-sessions.ts'
import { ClassicPool, principalKey, type Principal } from './gooci-classic-pool.ts'
import { sendHttp, sendStream } from './gooci-classic-transport.ts'

// A generation is not an identity or credential. Reject a stale tab even if the
// browser has already replaced its employee cookie. Never reuse old UI state.
function guard(id: string) {
  return `<meta name="gooci-managed-models" content="true"><script>(()=>{
    const id=${JSON.stringify(id)}, send=window.fetch.bind(window), key='classic-generation';
    const lock=()=>{document.documentElement.replaceChildren();location.replace('/')};
    const local=window.localStorage;
    addEventListener('storage',e=>{if(e.key===key&&e.newValue!==id)lock()});
    addEventListener('pageshow',e=>{if(e.persisted||local.getItem(key)!==id)lock()});
    local.setItem(key,id);
    for(const name of ['localStorage','sessionStorage']){
      const values=new Map();
      Object.defineProperty(window,name,{value:{get length(){return values.size},key:n=>Array.from(values.keys())[n]??null,
        getItem:k=>values.get(String(k))??null,setItem:(k,v)=>values.set(String(k),String(v)),removeItem:k=>values.delete(String(k)),clear:()=>values.clear()}});
    }
    const api=u=>u.origin===location.origin&&(u.pathname.startsWith('/api/')||u.pathname.startsWith('/gooci/'));
    window.fetch=async(input,init)=>{
      const u=new URL(input instanceof Request?input.url:input,location.href);
      if(!api(u))return send(input,init);
      const headers=new Headers(init?.headers??input?.headers);headers.set('x-classic-page',id);
      const r=await send(input,{...init,headers});if(r.status===401||r.status===409&&r.headers.has('x-classic-stale'))lock();return r
    };
    const open=XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open=function(...args){open.apply(this,args);if(api(new URL(args[1],location.href)))this.setRequestHeader('x-classic-page',id)};
    const W=window.Worker;
    if(W)window.Worker=class extends W{
      constructor(url,options){super(url,options);this.upload=options?.name==='dsh-file-upload'}
      postMessage(m,...args){
        if(this.upload&&m?.url&&api(new URL(m.url,location.href)))m={...m,headers:{...m.headers,'x-classic-page':id}};
        return super.postMessage(m,...args)
      }
    };
    const WS=window.WebSocket;
    window.WebSocket=class extends WS{constructor(url,...rest){const u=new URL(url,location.href);if(u.host===location.host&&u.pathname==='/api/remote.mux')u.searchParams.set('page',id);super(u,...rest)}};
  })()</script>`
}

import { employeeSkills, type SkillGateway } from './gooci-skills.ts'
import type { ModelGateway } from './gooci-classic-models.ts'

export function classicBoundary(ctx: Context, origin: string, pool: ClassicPool,
  sessions: ReturnType<typeof createGoociEmployeeSessions>, projects: (e: GoociEmployee) => Promise<{enterpriseId: string}>,
  gateway?: ModelGateway & { skills: SkillGateway }) {
  const pages = new WeakMap<GoociEmployee, string>()
  const owners = new WeakMap<GoociEmployee, string>()
  const scope = new AsyncLocalStorage<string>()
  const active = new Map<() => void, () => boolean>()
  const removeTap = ctx.webServer.tapIndex(html => {
    const page = scope.getStore()
    if (!page) throw new Error('Missing employee page')
    return html.replace(/<head(?:\s[^>]*)?>/i, tag => tag + guard(page))
  })
  const host = new URL(origin).host
  const trusted = (req: IncomingMessage) => req.headers.host === host && (!req.headers.origin || req.headers.origin === origin)
    && req.headers['sec-fetch-site'] !== 'cross-site'
  function expire() {
    for (const [close, live] of active) if (!live()) close()
  }
  async function actor(employee: GoociEmployee): Promise<Principal> {
    const owner = { ...employee, enterpriseId: (await projects(employee)).enterpriseId }
    const key = principalKey(owner)
    if (owners.has(employee) && owners.get(employee) !== key) throw new Error('Employee scope changed')
    owners.set(employee, key)
    return owner
  }
  async function forward(req: IncomingMessage, output: ServerResponse | Duplex, head?: Buffer) {
    const token = goociEmployeeCookie(req.headers)
    const employee = sessions.identify(token)
    const url = new URL(req.url!, origin)
    const page = head ? url.searchParams.get('page') : req.headers['x-classic-page']
    if (!employee || !page || page !== pages.get(employee) || !trusted(req)) return output.destroy()
    const live = () => sessions.identify(token) === employee
    try {
      const owner = await actor(employee)
      if (!live() || output.destroyed) return output.destroy()
      const lease = await pool.acquire(owner)
      if (!live() || output.destroyed) { lease.release(); output.destroy(); return }
      const close = () => { output.destroy() }
      active.set(close, live)
      let checking = false
      const timer = setInterval(async () => {
        if (!live()) return close()
        if (checking) return
        checking = true
        try { await actor(employee); if (!live()) close() }
        catch { close() } finally { checking = false }
      }, 5000).unref()
      output.once('close', () => { clearInterval(timer); active.delete(close); lease.release() })
      if (head) sendStream(req, output as Duplex, head, lease.channel)
      else sendHttp(req, output as ServerResponse, lease.channel)
    } catch {
      if (!head && !(output as ServerResponse).headersSent) { (output as ServerResponse).writeHead(503); output.end() }
      else output.destroy()
    }
  }
  const dispose = ctx.webServer.installBoundary({
    async http(req, res, next) {
      const path = new URL(req.url!, origin).pathname
      if (path === '/gooci/session') res.once('finish', expire)
      if (path === '/gooci/enter' || (path === '/gooci/session' && req.method === 'POST')) return next()
      const employee = sessions.identify(goociEmployeeCookie(req.headers))
      if (!employee || !trusted(req)) { res.writeHead(401); res.end(); return }
      let page = pages.get(employee)
      if (!page) { page = randomUUID(); pages.set(employee, page) }
      res.setHeader('Cache-Control', 'private, no-store')
      if (path === '/api') { res.writeHead(404); res.end(); return }
      if (path.startsWith('/api/') || path.startsWith('/gooci/')) {
        if (req.headers['x-classic-page'] !== page) { res.writeHead(409, { 'x-classic-stale': '1' }); res.end(); return }
        if (path === '/gooci/skills' || path === '/gooci/skill-exchange') {
          if (!gateway || (path === '/gooci/skill-exchange' && (req.headers.origin !== origin ||
              (req.headers['sec-fetch-site'] && req.headers['sec-fetch-site'] !== 'same-origin')))) {
            res.writeHead(403); res.end(); return
          }
          const token = goociEmployeeCookie(req.headers)
          try {
            const principal = await actor(employee)
            const live = () => sessions.identify(token) === employee && pages.get(employee) === page
            if (!live()) { res.writeHead(401); res.end(); return }
            if (path === '/gooci/skill-exchange') {
              const { employeeExchange } = await import('./gooci-skills.ts')
              await employeeExchange(req, res, principal, gateway.skills, live, pool)
            } else await employeeSkills(req, res, principal, gateway, gateway.skills, live)
          } catch { if (!res.headersSent) res.writeHead(403); res.end() }
          return
        }
        if (path.startsWith('/api/')) { await forward(req, res); return }
      }
      return scope.run(page, next)
    },
    async upgrade(req, socket, head) {
      if (new URL(req.url!, origin).pathname !== '/api/remote.mux') { socket.destroy(); return }
      await forward(req, socket, head)
    },
  })
  return () => { dispose(); removeTap(); for (const close of active.keys()) close(); pool.close() }
}
