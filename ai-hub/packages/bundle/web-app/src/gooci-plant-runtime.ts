import { enforceComputeLimits, plantBudget, type Policy } from './gooci-plant-limits.ts'
import type { PlantRecord } from './gooci-plant-store.ts'

export { plantBudget }

let shared: ReturnType<typeof plantBudget> | undefined
export function operatorBudget() {
  const raw = process.env.GOOCI_PLANT_RUNTIME
  return raw === undefined ? undefined : shared ??= plantBudget(raw)
}

export type ServiceStatus = { serviceState: 'running' | 'starting' | 'failed' | 'stopped'; serviceMessage?: string }
const stopped = (state: string) => /^(created|exited):/.test(state)
const ready = (state: string) => state === 'running:' || state === 'running:healthy'

/** One transition per project. A lease includes admission, limit verification, startup and all awaited work. */
export function managedProject(plant: PlantRecord, budget: ReturnType<typeof plantBudget>, rule: Policy,
  execute: (args: string[]) => Promise<string>, resolve: () => Promise<string[] | undefined>,
  publish: (state: ServiceStatus) => void, closed: () => boolean, now: () => number) {
  const key = `${plant.deploymentId}/${plant.id}`
  const inspect = (id: string) => execute(['container', 'inspect', '--format',
    '{{.State.Status}}:{{if .State.Health}}{{.State.Health.Status}}{{end}}', id])
  let lastUse = now()
  let leases = 0
  let drained: (() => void) | undefined
  let draining: Promise<void> | undefined
  let wake: Promise<void> | undefined
  let pending = Promise.resolve()
  function queue(action: () => Promise<void>) {
    const result = pending.then(action)
    pending = result.catch(() => {})
    return result
  }
  async function transition(action: 'observe' | 'tick' | 'wake' | 'stop') {
    const started: string[] = []
    let ids: string[] | undefined
    let denied = false
    let limiting = false
    try {
      ids = await resolve()
      if (!ids?.length) throw new Error()
      const states = await Promise.all(ids.map(inspect))
      const active = states.some(s => !stopped(s))
      budget.account(key, active)
      if (action === 'observe' || closed()) return
      const sleep = action === 'stop' || rule.mode === 'disabled'
        || (rule.mode === 'on-demand' && action !== 'wake' && !leases && now() - lastUse >= rule.idleMs)
      if (sleep) {
        if (leases) return
        for (const [i, id] of [...ids.entries()].reverse()) {
          if (stopped(states[i]!)) continue
          await execute(['container', 'stop', id])
          if (!stopped(await inspect(id))) throw new Error()
        }
        budget.account(key, false)
        publish({ serviceState: 'stopped' })
        return
      }
      if (rule.mode === 'on-demand' && action === 'tick') {
        publish({ serviceState: !active ? 'stopped' : states.every(ready) ? 'running' : 'starting' })
        return
      }
      denied = true
      budget.reserve(key)
      denied = false
      publish({ serviceState: 'starting' })
      limiting = rule.mode === 'on-demand'
      const verify = limiting ? await enforceComputeLimits(key, rule, ids, states, execute) : undefined
      limiting = false
      for (const [i, id] of ids.entries()) {
        if (closed()) throw new Error()
        if (stopped(states[i]!)) {
          started.push(id)
          await execute(['container', 'start', id])
          states[i] = await inspect(id)
        }
        if (verify) {
          limiting = true
          await verify(i, 'running')
          limiting = false
        }
        const s = states[i]!
        if (!ready(s) && s !== 'running:starting' && !s.startsWith('restarting:')) throw new Error()
      }
      publish({ serviceState: states.every(ready) ? 'running' : 'starting' })
    } catch {
      if (!denied) {
        // Resident bindings may include databases. A failed recovery must never stop them.
        if (rule.mode === 'on-demand') {
          for (const id of started.reverse()) {
            try { if (!stopped(await inspect(id))) await execute(['container', 'stop', id]) } catch { /* Reinspect below. */ }
          }
        }
        const inactive = ids?.length && await Promise.all(ids.map(inspect)).then(all => all.every(stopped), () => false)
        budget.account(key, !inactive)
      }
      const message = denied ? '项目资源预算不足' : limiting ? '计算容器硬限额无法确认' : '项目容器状态无法确认'
      publish({ serviceState: 'failed', serviceMessage: message })
      throw new Error(message)
    }
  }
  return {
    sync: (observe = false) => queue(() => transition(observe ? 'observe' : 'tick')).catch(() => {}),
    async use<T>(task: () => Promise<T>) {
      if (closed() || draining || rule.mode === 'disabled') throw new Error('项目不可用')
      leases++
      try {
        await (wake ??= queue(() => transition('wake')).finally(() => { wake = undefined }))
        if (closed()) throw new Error('项目不可用')
        return await task()
      } finally {
        lastUse = now()
        if (!--leases) drained?.()
      }
    },
    sleep() {
      if (rule.mode !== 'on-demand' || closed()) throw new Error('项目不可休眠')
      return draining ??= (async () => {
        if (leases) await new Promise<void>(done => { drained = done })
        await queue(() => transition('stop'))
      })().finally(() => { draining = undefined; drained = undefined })
    },
  }
}
