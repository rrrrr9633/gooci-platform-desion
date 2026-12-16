type Execute = (args: string[]) => Promise<string>
export type Resources = { cpuMillis: number; memoryMiB: number; pids?: number }
export type Policy = Resources & ({ mode: 'resident' | 'disabled' } | { mode: 'on-demand'; idleMs: number })
type Config = { node: Resources; tenants: Record<string, Resources>; projects: Record<string, Policy> }
const positive = (n: number) => Number.isSafeInteger(n) && n > 0
const resources = (r: Resources) => r && positive(r.cpuMillis) && positive(r.memoryMiB)
  && (r.pids === undefined || positive(r.pids))
const amount = (rule: Resources, field: keyof Resources) => rule[field] ?? 64

/** Unobserved groups hold their declared cost. PID ceilings on the node and deployment are optional. */
export function plantBudget(raw: string) {
  const { node, tenants, projects } = JSON.parse(raw) as Config
  const policies = new Map(Object.entries(projects))
  const held = new Set(policies.keys())
  if (!resources(node) || Array.isArray(projects) || Array.isArray(tenants)) throw new Error('Invalid plant limits')
  for (const [key, rule] of policies) {
    const tenant = key.split('/')[0]!
    if (!/^[^/]+\/[^/]+$/.test(key) || !Object.hasOwn(tenants, tenant) || !resources(tenants[tenant]!)
      || !resources(rule) || !['resident', 'on-demand', 'disabled'].includes(rule.mode)
      || (rule.mode === 'on-demand' && !positive(rule.idleMs))) throw new Error('Invalid plant policy')
  }
  return {
    policy: (key: string) => policies.get(key),
    account(key: string, active: boolean) {
      if (active) held.add(key)
      else held.delete(key)
    },
    reserve(key: string) {
      const prefix = key.slice(0, key.indexOf('/'))
      const tenant = tenants[prefix]!
      const cost = policies.get(key)!
      for (const field of ['cpuMillis', 'memoryMiB', 'pids'] as const) {
        let local = (tenant[field] ?? Infinity) - amount(cost, field)
        let total = (node[field] ?? Infinity) - amount(cost, field)
        for (const other of held) {
          if (other === key) continue
          const used = amount(policies.get(other)!, field)
          total -= used
          if (other.startsWith(`${prefix}/`)) local -= used
        }
        if (local < 0 || total < 0) throw new Error('项目资源预算不足')
      }
      held.add(key)
    },
  }
}

const format = [
  '{{.Id}}', '{{json (index .Config.Labels "gooci.plant")}}', '{{.State.Status}}',
  '{{.HostConfig.NanoCpus}}', '{{.HostConfig.Memory}}', '{{.HostConfig.PidsLimit}}',
].join(':')

/** Called only after the service verifies every stateless binding. Never resize a running container. */
export async function enforceComputeLimits(key: string, rule: Policy, ids: string[], states: string[], execute: Execute) {
  const count = ids.length
  const shares = ids.map((id, index) => {
    const share = (total: number) => Math.floor(total / count) + Number(index < total % count)
    const cpu = share(rule.cpuMillis)
    const memory = share(rule.memoryMiB) * 1048576
    const pids = share(rule.pids ?? 64)
    if (!/^[a-f0-9]{64}$/.test(id) || cpu < 10 || memory < 6 * 1048576 || pids < 1
      || !positive(cpu * 1000000) || !positive(memory) || pids > 2147483647) throw new Error('Invalid compute share')
    return { id, cpu, memory, pids }
  })
  if (await execute(['info', '--format', '{{.CPUCfsQuota}}:{{.MemoryLimit}}:{{.PidsLimit}}']) !== 'true:true:true') {
    throw new Error('Docker hard limits unavailable')
  }
  const inspect = (id: string) => execute(['container', 'inspect', '--format', format, id])
  const prefix = (id: string, state: string) => `${id}:${JSON.stringify(key)}:${state}:`
  const expected = ({ cpu, memory, pids }: typeof shares[number]) => `${cpu * 1000000}:${memory}:${pids}`
  const updates: typeof shares = []
  for (const [i, share] of shares.entries()) {
    const state = states[i]!.split(':')[0]!
    const actual = await inspect(share.id)
    const start = prefix(share.id, state)
    if (!actual.startsWith(start)) throw new Error('Unexpected binding or state')
    if (actual === start + expected(share)) continue
    if (state !== 'exited' && state !== 'created') throw new Error('Active limits differ')
    updates.push(share)
  }
  for (const { id, cpu, memory, pids } of updates) {
    await execute(['container', 'update', '--cpus', (cpu / 1000).toFixed(3), '--memory', String(memory),
      '--memory-swap', String(memory), '--pids-limit', String(pids), id])
  }
  async function verify(index: number, state: string) {
    const share = shares[index]!
    if (await inspect(share.id) !== prefix(share.id, state) + expected(share)) throw new Error('Limit mismatch')
  }
  // The entire group must pass before the first start, including members already running.
  for (const i of shares.keys()) await verify(i, states[i]!.split(':')[0]!)
  return verify
}
