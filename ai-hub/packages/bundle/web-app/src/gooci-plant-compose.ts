import { realpath } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import type { PlantRecord } from './gooci-plant-store.ts'

/** Discover only a complete, unambiguous Compose group rooted in this project's sandbox. */
export async function discoverCompose(root: string, plant: PlantRecord, execute: (args: string[]) => Promise<string>, reserved: Set<string>) {
  if (!/^EXT_[A-Z0-9_]+$/.test(plant.appCode) || !/^[a-f0-9-]{36}$/i.test(plant.id)
    || plant.sandboxRel !== `.gooci-plants/${plant.id}`) return
  const sandbox = join(await realpath(root), plant.sandboxRel)
  if (await realpath(sandbox) !== sandbox) return
  const project = plant.appCode.toLowerCase().replaceAll('_', '-')
  const output = await execute(['container', 'ls', '--all', '--no-trunc', '--filter',
    `label=com.docker.compose.project=${project}`, '--format', '{{.ID}}'])
  const ids = output.trim().split(/\s+/)
  if (ids.length > 12 || new Set(ids).size !== ids.length || ids.some(id => !/^[a-f0-9]{64}$/.test(id) || reserved.has(id))) return
  const fields = ['project', 'project.working_dir', 'service', 'oneoff']
  const format = fields.map(key => `{{json (index .Config.Labels "com.docker.compose.${key}")}}`).join('\t')
  const group = new Map<string, string>()
  for (const id of ids) {
    const values = (await execute(['container', 'inspect', '--format', format, id])).split('\t').map(v => JSON.parse(v) as unknown)
    const [name, directory, service, oneOff] = values
    if (name !== project || typeof directory !== 'string' || resolve(directory) !== sandbox || directory !== sandbox
      || typeof service !== 'string' || !/^[a-zA-Z0-9][a-zA-Z0-9_.-]*$/.test(service) || group.has(service)
      || String(oneOff).toLowerCase() !== 'false') return
    group.set(service, id)
  }
  const services = [...group.keys()].sort()
  if (plant.composeServices && JSON.stringify(plant.composeServices) !== JSON.stringify(services)) return
  const priority = (s: string) => /(?:^|[-_])(db|mysql|redis|postgres)$/.test(s) ? 0 : /(?:^|[-_])(web|frontend|nginx)$/.test(s) ? 2 : 1
  const front = services.filter(s => /(?:^|[-_.])(frontend|web|nginx|ui|client)$/i.test(s))
  return { services, frontend: front.length === 1 ? group.get(front[0]!) : undefined,
    ids: [...services].sort((a,b) => priority(a) - priority(b)).map(s => group.get(s)!) }
}

/** Only a single published web endpoint on a running frontend is suitable for prefill. */
export function mappedFrontend(raw: string): string | undefined {
  const [state, json] = raw.split('\t')
  if (!json || !['running:', 'running:healthy'].includes(state ?? '')) return
  const ports = JSON.parse(json) as Record<string, { HostIp: string; HostPort: string }[] | null>
  const urls = new Set<string>()
  for (const [key, bindings] of Object.entries(ports)) {
    if (!key.endsWith('/tcp')) continue
    for (const { HostIp, HostPort } of bindings ?? []) {
      if (!['127.0.0.1', '0.0.0.0'].includes(HostIp) || !/^[1-9]\d{0,4}$/.test(HostPort) || Number(HostPort) > 65535) continue
      urls.add(`${key === '443/tcp' ? 'https' : 'http'}://127.0.0.1:${HostPort}/`)
    }
  }
  return urls.size === 1 ? [...urls][0] : undefined
}
