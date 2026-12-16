import { fail } from '@gooci/dsh-analytics-core'

export class QueryScheduler {
  constructor() { this.queue = []; this.users = new Map(); this.tenants = new Map(); this.closed = false; this.active = 0 }
  run(principal, signal, fn) {
    if (this.closed) fail('SERVICE_CLOSED', '服务正在关闭。', 503)
    if (this.queue.length >= 64) fail('QUERY_BUSY', '查询队列已满，请稍后重试。', 429)
    return new Promise((resolve, reject) => {
      const job = { principal, signal, fn, resolve, reject, key: `${principal.tenantId}:${principal.userId}` }
      job.abort = () => { const i = this.queue.indexOf(job); if (i >= 0) { this.queue.splice(i, 1); reject(signal.reason); } }
      signal.addEventListener('abort', job.abort, { once: true }); this.queue.push(job)
      if (signal.aborted) job.abort(); else this.drain()
    })
  }
  drain() {
    for (let i = 0; i < this.queue.length && this.active < 32;) {
      const j = this.queue[i], tenant = j.principal.tenantId
      if ((this.users.get(j.key) ?? 0) >= 2 || (this.tenants.get(tenant) ?? 0) >= 8) { i++; continue }
      this.active++; this.queue.splice(i, 1); j.signal.removeEventListener('abort', j.abort)
      this.users.set(j.key, (this.users.get(j.key) ?? 0) + 1); this.tenants.set(tenant, (this.tenants.get(tenant) ?? 0) + 1)
      Promise.resolve().then(j.fn).then(j.resolve, j.reject).finally(() => {
        for (const [map, key] of [[this.users, j.key], [this.tenants, tenant]]) { const n = map.get(key) - 1; if (n) map.set(key, n); else map.delete(key) }
        this.active--; this.drain()
      })
    }
  }
  close() { this.closed = true; for (const j of this.queue.splice(0)) { j.signal.removeEventListener('abort', j.abort); j.reject(new Error('Service closed')) } }
}
