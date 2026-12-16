import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { discoverCompose, mappedFrontend } from './gooci-plant-compose.ts'
import { managedProject, operatorBudget, type ServiceStatus } from './gooci-plant-runtime.ts'
import type { PlantRecord } from './gooci-plant-store.ts'

export type { ServiceStatus } from './gooci-plant-runtime.ts'
const run = promisify(execFile)
const docker = async (args: string[]) => (await run('docker', args, { timeout: 10000, maxBuffer: 65536 })).stdout.trim()

/** Only verified resident bindings can opt into a runtime policy. Temporary mode leaves previews alone. */
export function plantServices(deployment: string, config = process.env.GOOCI_PLANT_CONTAINERS ?? '{}',
  execute = docker, budget = operatorBudget(), now = Date.now) {
  const registered = new Map<string, string[]>()
  try {
    const ids = new Set<string>()
    for (const [key, values] of Object.entries(JSON.parse(config) as Record<string, unknown>)) {
      if (!Array.isArray(values) || !values.length || values.length > 12) throw new Error()
      for (const id of values) {
        if (typeof id !== 'string' || !/^[a-f0-9]{64}$/.test(id) || ids.has(id)) throw new Error()
        ids.add(id)
      }
      registered.set(key, values)
    }
  } catch { registered.clear() }
  const states = new Map<string, ServiceStatus>()
  const containers = (p: PlantRecord) => p.deploymentId === deployment ? registered.get(`${deployment}/${p.id}`) : undefined
  let closed = false
  let pending = Promise.resolve()
  function serial<T>(task: () => Promise<T>) {
    const next = pending.then(task)
    pending = next.then(() => {}, () => {})
    return next
  }
  async function discover(p: PlantRecord, root = process.cwd()) {
    if (p.deploymentId !== deployment || containers(p)) return
    return discoverCompose(root, p, execute, new Set([...registered.values()].flat())).catch(() => undefined)
  }
  const projects = new Map<string, ReturnType<typeof managedProject>>()
  const policy = (p: PlantRecord) => budget?.policy(`${deployment}/${p.id}`)
  async function resolve(p: PlantRecord, root: string) {
    return containers(p) ?? (p.composeServices?.length ? (await discover(p, root))?.ids : undefined)
  }
  // A mutable Compose group is never sufficient authority to stop a container.
  async function compute(p: PlantRecord) {
    const ids = containers(p)
    if (!ids?.length) throw new Error('未登记独立计算容器')
    for (const id of ids) {
      const format = [
        '{{index .Config.Labels "gooci.stateless"}}', '{{index .Config.Labels "gooci.plant"}}',
        '{{len .Mounts}}', '{{.HostConfig.RestartPolicy.Name}}', '{{.HostConfig.Privileged}}',
        '{{.HostConfig.NetworkMode}}', '{{index .Config.Labels "com.docker.compose.project"}}',
        '{{.Config.Image}}', '{{.Name}}',
      ].join('\t')
      const info = await execute(['container', 'inspect', '--format', format, id])
      const [role, owner, mounts, restart, privileged, network, compose, image, name] = info.split('\t')
      if (role !== 'compute' || owner !== `${deployment}/${p.id}` || mounts !== '0' || restart !== 'no'
        || privileged !== 'false' || network !== 'bridge' || compose !== '' || !image || !name
        || /(?:^|[^a-z])(db|mysql|mariadb|mongo\w*|redis|postgres\w*|mssql|oracle|clickhouse)(?:$|[^a-z])/i.test(`${image} ${name}`)) {
        throw new Error('不是隔离的无状态计算容器')
      }
    }
    return ids
  }
  function isPilot(p: PlantRecord) {
    return p.deploymentId === deployment && p.mode === 'resident' && policy(p)?.mode === 'on-demand'
      && containers(p)?.length === 1
  }
  async function pilotOrigin(p: PlantRecord) {
    if (!isPilot(p)) throw new Error('未配置按需试点')
    const [id] = await compute(p)
    const output = await execute(['container', 'inspect', '--format', '{{json .NetworkSettings.Ports}}', id!])
    const ports = JSON.parse(output) as Record<string, { HostIp: string; HostPort: string }[]>
    const binding = ports['80/tcp']
    const port = binding?.[0]?.HostPort
    if (Object.keys(ports).length !== 1 || binding?.length !== 1 || binding[0]?.HostIp !== '127.0.0.1'
      || !port || !/^\d{5}$/.test(port) || Number(port) < 49152 || Number(port) > 65535) throw new Error('非隔离映射')
    return `http://127.0.0.1:${port}`
  }
  function runtime(p: PlantRecord, root: string) {
    const rule = policy(p)
    if (!budget || !rule || p.deploymentId !== deployment || p.mode !== 'resident') return
    let project = projects.get(p.id)
    if (!project) {
      project = managedProject(p, budget, rule, execute,
        () => rule.mode === 'resident' ? resolve(p, root) : compute(p),
        state => states.set(p.id, state), () => closed, now)
      projects.set(p.id, project)
    }
    return project
  }
  async function sync(p: PlantRecord, root = process.cwd()) {
    if (closed || p.deploymentId !== deployment) return
    if (p.mode !== 'resident') {
      states.delete(p.id)
      return
    }
    const project = runtime(p, root)
    if (project) return project.sync()
    const ids = await resolve(p, root)
    if (!ids) {
      states.set(p.id, { serviceState: 'failed', serviceMessage: '无法核实项目容器，请检查 Docker、Compose 项目名、目录和服务清单' })
      return
    }
    states.set(p.id, { serviceState: 'starting' })
    try {
      let ready = true
      const inspect = (id: string) => execute(['container', 'inspect', '--format', '{{.State.Status}}:{{if .State.Health}}{{.State.Health.Status}}{{end}}', id])
      for (const id of ids) {
        if (closed) return
        let status = await inspect(id)
        if (!closed && /^(created|exited):/.test(status)) {
          await execute(['container', 'start', id])
          status = await inspect(id)
        }
        if (status === 'running:starting' || status.startsWith('restarting:')) ready = false
        else if (status !== 'running:' && status !== 'running:healthy') throw new Error()
      }
      states.set(p.id, { serviceState: ready ? 'running' : 'starting' })
    } catch {
      states.set(p.id, { serviceState: 'failed', serviceMessage: '容器未就绪，请检查 Docker、容器登记和端口占用' })
    }
  }
  return {
    serial, containers, discover, sync, isPilot, pilotOrigin,
    async withRuntime<T>(p: PlantRecord, root: string, task: () => Promise<T>) {
      const project = runtime(p, root)
      if (!project) throw new Error('未配置运行策略')
      return project.use(async () => {
        if (states.get(p.id)?.serviceState !== 'running') throw new Error('项目未就绪')
        return task()
      })
    },
    async sleep(p: PlantRecord, root: string) {
      const project = runtime(p, root)
      if (!project) throw new Error('未配置运行策略')
      return project.sleep()
    },
    async frontendUrl(p: PlantRecord, root: string) {
      if (p.deploymentId !== deployment) return
      try {
        const assigned = containers(p)
        const group = assigned ? undefined : await discover(p, root)
        let frontend = group?.frontend
        if (assigned) {
          const matches = []
          for (const id of assigned) {
            const service = await execute(['container', 'inspect', '--format', '{{index .Config.Labels "com.docker.compose.service"}}', id])
            if (/(?:^|[-_.])(frontend|web|nginx|ui|client)$/i.test(service)) matches.push(id)
          }
          if (matches.length === 1) frontend = matches[0]
        }
        if (!frontend) return
        return mappedFrontend(await execute(['container', 'inspect', '--format',
          '{{.State.Status}}:{{if .State.Health}}{{.State.Health.Status}}{{end}}\t{{json .NetworkSettings.Ports}}', frontend]))
      } catch { return undefined }
    },
    view(p: PlantRecord): PlantRecord {
      const binding = containers(p) ? 'configured' : p.composeServices?.length ? 'compose' : 'none'
      const initial: ServiceStatus = { serviceState: (policy(p)?.mode ?? 'resident') === 'resident' ? 'starting' : 'stopped' }
      return { ...p, binding, ...(p.mode === 'resident' ? states.get(p.id) ?? initial : {}) }
    },
    watch(load: () => Promise<PlantRecord[]>, root = process.cwd()) {
      let timer: ReturnType<typeof setTimeout> | undefined
      const tick = async () => {
        try {
          const rows = await load()
          for (const row of rows) {
            if (closed) return
            await runtime(row, root)?.sync(true)
          }
          for (const row of rows) {
            if (closed) return
            if (row.deploymentId !== deployment || row.mode !== 'resident') continue
            await serial(async () => {
              const current = (await load()).find(p => p.id === row.id && p.deploymentId === deployment)
              if (current) await sync(current, root)
            })
          }
        } catch { /* A temporarily unavailable catalog is retried on the next interval. */ }
        if (!closed) timer = setTimeout(tick, 30000)
      }
      void tick()
      return () => { closed = true; clearTimeout(timer) }
    },
  }
}
