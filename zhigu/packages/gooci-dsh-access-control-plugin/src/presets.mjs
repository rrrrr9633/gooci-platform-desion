import PresetRegistry from '@deepseek-ai/dsh-agent-preset-registry'
import { createHash } from 'node:crypto'
import { StoreAccessError } from '@gooci/dsh-storage'
import { ANALYTICS_INSTRUCTIONS } from '@gooci/dsh-analytics-core'

/** Publish only authorized immutable solution compositions in ordinary user runtimes. */
export default class GovernedPresets extends PresetRegistry {
  constructor(ctx, config) { super(ctx, config); this.access = ctx.goociAccess; this.deployed = new Map(); this.solutionDisposers = new Map(); this.boundFingerprints = new WeakMap(); this.syncTail = Promise.resolve() }
  credentialFingerprint(solution) { return createHash('sha256').update(JSON.stringify(solution.manifest.mcps.map(id => ({ binding: this.access.snapshot.bindings.find(row => row.resourceId === id), config: this.access.snapshot.resources.find(row => row.id === id)?.config })))).digest('hex') }
  credentialCurrent(ctx, solution) { return this.boundFingerprints.get(ctx) === this.credentialFingerprint(solution) }
  deploymentDefinition(id) { return this.deployed.get(id) }
  get defaultId() {
    if (this.access.snapshot?.platform && !this.access.snapshot.preferredSolution) return super.defaultId
    try { return `gooci:${this.access.solution().id}` } catch { return 'gooci:unavailable' }
  }
  async register(definition) {
    this.deployed.set(definition.id, definition)
    if (this.access.snapshot?.platform) return super.register(definition)
    await this.syncSolutions()
    return () => { this.deployed.delete(definition.id) }
  }
  async syncSolutions() {
    const run = this.syncTail.then(async () => {
      const snapshot = await this.access.refresh()
      for (const solution of snapshot.solutions.filter(row => row.available)) {
        if (snapshot.platform && solution.tenantId && solution.tenantId !== snapshot.tenantId) continue
        const config = solution.manifest.snapshots[solution.manifest.preset]?.config ?? snapshot.resources.find(row => row.id === solution.manifest.preset)?.config
        const definition = config?.definition ?? this.deployed.get(config?.presetId)
        if (!definition || solution.manifest.mcps.some(id => (snapshot.resources.find(row => row.id === id)?.config ?? solution.manifest.snapshots[id].config).credentialRequired && !snapshot.bindings.find(row => row.resourceId === id)?.credential)) continue
        const fingerprint = this.credentialFingerprint(solution)
        const existing = this.solutionDisposers.get(solution.id)
        if (existing?.fingerprint === fingerprint) continue
        if (existing) { await existing.dispose(); this.solutionDisposers.delete(solution.id) }
        const plugins = JSON.parse(JSON.stringify(definition.plugins)).filter(plugin => !solution.manifest.analytics && !this.access.principal.integration || ['@deepseek-ai/dsh-persona', '@deepseek-ai/dsh-time-context', '@deepseek-ai/dsh-tool-ask-user'].includes(plugin.name))
        if (solution.manifest.instructions || solution.manifest.analytics) {
          const persona = plugins.find(row => row.name === '@deepseek-ai/dsh-persona')
          if (persona) persona.config = { ...persona.config, prefix: solution.manifest.analytics ? ANALYTICS_INSTRUCTIONS + '\n\n' + solution.manifest.instructions : solution.manifest.instructions + '\n\n' + persona.config.prefix }
        }
        for (const mcpId of solution.manifest.mcps) {
          if (solution.manifest.analytics) continue
          const mcp = snapshot.resources.find(row => row.id === mcpId)?.config ?? solution.manifest.snapshots[mcpId].config
          const credential = this.access.authority.decrypt(snapshot.bindings.find(row => row.resourceId === mcpId)?.credential)
          const headers = JSON.parse(this.access.authority.decrypt(snapshot.bindings.find(row => row.resourceId === mcpId)?.headers) ?? '{}')
          plugins.push({ id: 'gooci-mcp-' + mcp.serverName, name: mcp.transport === 'sse' || mcp.userIdentity ? '@gooci/dsh-access-control-plugin/mcp' : '@deepseek-ai/dsh-mcp-client', config: {
            resourceId: mcpId, userIdentity: Boolean(mcp.userIdentity), transport: mcp.transport ?? 'streamable-http', serverName: mcp.serverName, url: mcp.url, failOnStartupError: true,
            headers: { ...headers, 'X-Gooci-Tenant': snapshot.tenantId, ...(credential ? { Authorization: 'Bearer ' + credential } : {}) },
          } })
        }
        const dispose = await super.register({ ...definition, id: `gooci:${solution.id}`, name: `${solution.name} · v${solution.version}`, plugins })
        this.solutionDisposers.set(solution.id, { fingerprint, dispose })
      }
    })
    this.syncTail = run.catch(() => {})
    return run
  }
  async list() {
    await this.syncSolutions()
    const rows = await super.list()
    if (this.access.snapshot.platform) return rows
    const allowed = new Set(this.access.snapshot.solutions.filter(row => row.available).map(row => `gooci:${row.id}`))
    return rows.filter(row => allowed.has(row.id)).map(row => row.broken ? { ...row, broken: '方案依赖初始化失败，请联系管理员。' } : row)
  }
  async resolve(id) {
    await this.syncSolutions()
    const value = await super.resolve(this.access.snapshot.platform ? id : `gooci:${this.access.solution(id).id}`)
    return !this.access.snapshot.platform && value.broken ? { ...value, broken: '方案依赖初始化失败，请联系管理员。' } : value
  }
  async mount(ctx, id) {
    await this.syncSolutions()
    const solution = this.access.snapshot.platform && !id?.startsWith('gooci:') ? undefined : this.access.solution(id)
    let value
    try { value = await super.mount(ctx, solution ? `gooci:${solution.id}` : id) }
    catch (error) { if (solution) throw new StoreAccessError('SOLUTION_UNAVAILABLE', '方案依赖初始化失败，请联系管理员。', 503); throw error }
    if (solution) this.boundFingerprints.set(ctx, this.credentialFingerprint(solution))
    return value
  }
  composeFrom(ctx, parent) { const id = super.composeFrom(ctx, parent); if (this.boundFingerprints.has(parent)) this.boundFingerprints.set(ctx, this.boundFingerprints.get(parent)); return id }
  async select(agent, agentPreset) {
    await this.syncSolutions()
    const selected = this.access.snapshot.platform ? agentPreset : `gooci:${this.access.solution(agentPreset).id}`
    if (!this.access.snapshot.platform || selected?.startsWith('gooci:')) {
      const solution = this.access.solution(selected)
      const value = await super.select(agent, selected)
      await this.access.authority.store.bindNativeSession(this.access.principal, agent.id, solution.id, true)
      this.access.restrict(agent); return value
    }
    const value = await super.select(agent, selected)
    this.access.restrict(agent); return value
  }
  async readDocument(agentPreset) {
    await this.access.refresh()
    if (!this.access.snapshot.platform) throw new StoreAccessError('PRESET_CONFIGURATION_PRIVATE', '预设实现和连接凭证由管理员维护。')
    return super.readDocument(agentPreset)
  }
  async acquireScope(id) {
    await this.syncSolutions()
    return super.acquireScope(this.access.snapshot.platform ? id : `gooci:${this.access.solution(id).id}`)
  }
}
