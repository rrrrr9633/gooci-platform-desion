// Host-only policy. A managed worker starts with a snapshot from its parent;
// neither settings.yaml nor the credentials store is a source of model authority.
const env = typeof process === 'undefined' ? undefined : process.env
const noModels = '当前企业暂无可用模型，请联系管理员'

class ManagedModels {
  private readonly origin: string
  private readonly capability: string
  private current: readonly string[]
  private pending: Promise<void> | undefined
  private readonly listeners = new Set<() => void>()

  constructor() {
    const port = Number(env?.GOOCI_MODEL_PORT)
    const key = env?.GOOCI_MODEL_CAP
    if (!Number.isInteger(port) || port < 1 || port > 65535 || !key) throw new Error(noModels)
    this.origin = `http://127.0.0.1:${port}`
    this.capability = key
    this.current = this.parse(JSON.parse(env?.GOOCI_MODEL_ROUTES ?? '[]'))
    // Do not pass even the per-worker loopback capability to subprocesses.
    if (env) delete env.GOOCI_MODEL_CAP
  }

  private parse(value: unknown): string[] {
    return Array.isArray(value) ? value.filter((r): r is string =>
      typeof r === 'string' && /^(custom|deepseek-official)\/[A-Za-z0-9._-]+$/.test(r)) : []
  }

  get routes() { return this.current }
  get selection() {
    const [provider = '', model = ''] = (this.current[0] ?? '').split('/')
    return { provider, model }
  }
  url(provider: string) { return `${this.origin}/${provider}` }
  token() { return this.capability }
  includes(provider: string, model: string) { return this.current.includes(`${provider}/${model}`) }
  has(provider: string) { return this.current.some(route => route.startsWith(provider + '/')) }
  subscribe(fn: () => void) {
    this.listeners.add(fn)
    return () => { this.listeners.delete(fn) }
  }
  refresh() {
    return this.pending ??= this.load().finally(() => { this.pending = undefined })
  }
  private async load() {
    let next: string[] = []
    try {
      const res = await fetch(`${this.origin}/models`, { redirect: 'error', signal: AbortSignal.timeout(6500),
        headers: { Authorization: `Bearer ${this.capability}` } })
      if (res.ok) next = this.parse(await res.json())
    } catch { /* Fail closed, never use the previous snapshot on a failed lookup. */ }
    if (JSON.stringify(this.current) === JSON.stringify(next)) return
    this.current = next
    for (const listener of this.listeners) listener()
  }
}

export const managedModels = env?.GOOCI_CLASSIC_CHILD ? new ManagedModels() : undefined
