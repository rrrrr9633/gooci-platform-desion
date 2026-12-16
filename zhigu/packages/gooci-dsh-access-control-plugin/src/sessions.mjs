import SessionController from '@deepseek-ai/dsh-api-session-controller'
import { randomUUID } from 'node:crypto'
import { StoreAccessError } from '@gooci/dsh-storage'

/** Native session commands enforce current membership and retained solution versions. */
export default class GovernedSessions extends SessionController {
  static inject = [...SessionController.inject, 'agentPresets']
  constructor(ctx, config) { super(ctx, config); this.access = ctx.goociAccess }
  async create(request) {
    await this.access.refresh()
    if (this.access.snapshot.platform) return super.create(request)
    const sessionId = request.sessionId ?? `session-${randomUUID()}`
    // Explicit-id creation also restores sessions; an omitted preset retains their binding.
    const binding = await this.access.authority.store.nativeSessionBinding(this.access.principal, sessionId)
    const solution = this.access.solution(request.agentPreset ?? binding?.versionId)
    await this.access.authority.store.bindNativeSession(this.access.principal, sessionId, solution.id)
    return super.create({ ...request, sessionId, agentPreset: `gooci:${solution.id}` })
  }
  async checkSession(sessionId) {
    await this.ctx.agentPresets.syncSolutions()
    if (this.access.snapshot.platform) return
    const binding = await this.access.authority.store.nativeSessionBinding(this.access.principal, sessionId)
    if (binding) this.access.solution(binding.versionId)
    const result = await super.resolveAgent(sessionId)
    if ('error' in result) throw result.error
    const selected = this.access.versionFor(result.agent)
    const solution = this.access.solution(selected)
    if (binding && binding.versionId !== solution.id) throw new StoreAccessError('SOLUTION_LOCKED', '会话与授权方案版本不一致。')
    if (!binding) await this.access.authority.store.bindNativeSession(this.access.principal, sessionId, solution.id)
    // Credential rotations rebuild compositions without changing the persisted solution version.
    await this.ctx.agentPresets.recompose(result.agent.ctx, `gooci:${solution.id}`)
    this.access.restrict(result.agent)
  }
  async prompt(request, signal) { await this.checkSession(request.sessionId); return super.prompt(request, signal) }
  async updateQueue(request) { await this.checkSession(request.sessionId); return super.updateQueue(request) }
  async fork(request) {
    await this.checkSession(request.sessionId)
    const result = await super.fork(request)
    if (!this.access.snapshot.platform) {
      const binding = await this.access.authority.store.nativeSessionBinding(this.access.principal, request.sessionId)
      await this.access.authority.store.bindNativeSession(this.access.principal, result.sessionId, binding.versionId)
    }
    return result
  }
}
