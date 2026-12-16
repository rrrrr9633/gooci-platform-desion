import { StoreAccessError } from '@gooci/dsh-storage'
import { scopeOf, scopeParentOf } from '@deepseek-ai/dsh-scope'
import { TOOL_ACTIONS } from '@gooci/dsh-analytics-core'

/** Per-membership policy, owned by the trusted Host rather than by the browser or model. */
export class RuntimeAccess {
  constructor(authority, principal) { this.authority = authority; this.principal = Object.freeze({ ...principal }); this.checked = new WeakMap(); this.restrictions = new Map() }
  async refresh() {
    const snapshot = await this.authority.snapshot(this.principal)
    this.snapshot = snapshot; return snapshot
  }
  solution(id) {
    const wanted = id?.startsWith('gooci:') ? id.slice(6) : id
    const rows = this.snapshot?.solutions.filter(row => row.available) ?? []
    const row = rows.find(row => row.id === wanted) ?? rows.find(row => {
      const config = row.manifest.snapshots[row.manifest.preset]?.config ?? this.snapshot.resources.find(resource => resource.id === row.manifest.preset)?.config
      return config?.presetId === wanted && row.solutionId === `native-${wanted}`
    }) ?? (id === undefined ? rows.find(row => row.id === this.snapshot.preferredSolution) ?? rows.find(row => row.solutionId === 'native-standard') ?? rows[0] : undefined)
    if (!row) throw new StoreAccessError('SOLUTION_FORBIDDEN', '没有此方案的使用权限，或方案依赖已撤销。')
    for (const mcpId of row.manifest.mcps) {
      const config = this.snapshot.resources.find(resource => resource.id === mcpId)?.config ?? row.manifest.snapshots[mcpId].config
      if (config.credentialRequired && !this.snapshot.bindings.find(binding => binding.resourceId === mcpId)?.credential) throw new StoreAccessError('SOLUTION_UNCONFIGURED', '方案的 MCP 凭证尚未配置。')
    }
    return row
  }
  toolNames(solution) {
    return solution.manifest.tools.map(id => solution.manifest.snapshots[id]?.config ?? this.snapshot.resources.find(resource => resource.id === id)?.config).filter(config => {
      if (!config) return false
      const capability = TOOL_ACTIONS[config.toolName]
      // Dashboard tools enforce the current solution, capability and data scope
      // through the Host gateway; embedding does not remove those permissions.
      if (solution.manifest.analytics) return !config.mcpId && (capability ? solution.capabilities?.includes(capability) : config.toolName === 'ask_user_question')
      return !capability && (!this.principal.integration || config.mcpId || config.toolName === 'ask_user_question')
    }).map(config => config.toolName).filter(Boolean)
  }
  versionFor(agent) { return this.ctx.agentPresets.composedPreset(agent.ctx) }
  contextSolution(agent) {
    const id = this.versionFor(agent)
    try { return this.solution(id) } catch (error) {
      if (this.snapshot.platform && !id?.startsWith('gooci:') && error instanceof StoreAccessError && error.code === 'SOLUTION_FORBIDDEN') return undefined
      throw error
    }
  }
  restrict(agent) {
    if (this.updating) return
    this.updating = true
    try {
      this.restrictions.get(agent)?.(); this.restrictions.delete(agent)
      let solution
      try { solution = this.contextSolution(agent) } catch (error) { if (!(error instanceof StoreAccessError)) throw error }
      const known = agent.ctx.tools.schemas(scopeParentOf(scopeOf(agent.ctx))).map(row => row.name)
      const allowed = this.snapshot.platform && !solution?.manifest.analytics ? known.filter(name => !TOOL_ACTIONS[name]) : solution ? this.toolNames(solution) : []
      // Agent-scoped masks cover inherited preset tools. The final guard covers own registrations too.
      this.restrictions.set(agent, agent.ctx.tools.restrict({ allow: allowed.filter(name => known.includes(name) && name !== 'run_code') }))
    } finally { this.updating = false }
  }
  install(ctx) {
    this.ctx = ctx
    ctx.effect(() => this.authority.subscribe(() => { this.snapshot = undefined }))
    ctx.on('agent/created', async ({ agent }) => { await this.refresh(); this.restrict(agent) })
    ctx.on('agent/disposed', ({ agent }) => { this.restrictions.get(agent)?.(); this.restrictions.delete(agent) })
    ctx.on('tools/pre-execute', async (exec, next) => {
      try {
        await this.refresh()
        if (!exec.agent) return { kind: 'deny', reason: '工具调用缺少可信会话身份。' }
        const solution = this.contextSolution(exec.agent)
        if (this.snapshot.platform && !solution?.manifest.analytics && !TOOL_ACTIONS[exec.name]) this.checked.set(exec.token, { epoch: this.authority.epoch, revision: this.snapshot.revision })
        else {
          if (!solution) return { kind: 'deny', reason: '当前预设没有绑定分析方案，请在新对话中选择已授权的 AI 大屏方案；尚无方案时请管理员配置数据源并授权。' }
          if (!this.ctx.agentPresets.credentialCurrent(exec.agent.ctx, solution)) return { kind: 'deny', reason: '连接凭证已更新，请重新发起会话操作。' }
          if (!this.toolNames(solution).includes(exec.name)) return { kind: 'deny', reason: '当前方案没有此工具的执行权限。' }
          this.checked.set(exec.token, { epoch: this.authority.epoch, revision: this.snapshot.revision })
        }
        return await next()
      } catch (error) {
        return { kind: 'deny', reason: error instanceof StoreAccessError ? error.message : '无法确认当前权限，工具未执行。' }
      }
    }, { prepend: true })
    ctx.effect(() => ctx.tools.guard(exec => {
      const checked = this.checked.get(exec.token)
      return checked && checked.epoch === this.authority.epoch && checked.revision === this.snapshot?.revision ? undefined : '授权已变更，请重新发起操作。'
    }))
    ctx.on('tools/result', (exec, result) => {
      void this.authority.store.appendAudit({ tenantId: this.principal.tenantId, actorId: this.principal.userId,
        action: result.isError ? 'tool.failed' : 'tool.executed', target: exec.name,
        details: { sessionId: exec.agent?.id, versionId: exec.agent && this.versionFor(exec.agent), callId: exec.callId } }).catch(error => ctx.logger.error('Could not persist tool audit', error))
    })
    // Dynamic MCP tools are filtered before the next model turn. Execution always checks the exact manifest.
    ctx.on('tools/change', () => {
      if (!this.snapshot || this.updating) return
      for (const agent of [...this.restrictions.keys()]) this.restrict(agent)
    })
    ctx.provide('goociPolicyReady', true)
  }
}

export const name = 'gooci-resource-policy'
export const inject = ['tools', 'agentPresets', 'agents']
export function apply(ctx) { ctx.goociAccess.install(ctx) }
