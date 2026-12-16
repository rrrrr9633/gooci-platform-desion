import { realpathSync } from 'node:fs'
import { inside } from './runtime-workspace.mjs'

export const name = 'gooci-personal-runtime-policy'
export const inject = ['sessions', 'sessionProjectionCache']
export function apply(ctx) {
  const root = realpathSync(ctx.get('goociUser')?.workspaceRoot ?? process.env.GOOCI_WORKSPACE_ROOT)
  ctx.on('session/created', session => {
    if (!session.header.cwd || !inside(root, realpathSync(session.header.cwd))) throw new Error('会话只能使用个人工作目录。')
  }, { prepend: true })
  // The native list reads persisted projections for cold sessions. Drain the
  // latest cuts before this dependent plugin releases its native providers.
  ctx.effect(() => async () => {
    await Promise.all(ctx.sessions.list().map(session => ctx.sessionProjectionCache.write(session)))
  }, 'gooci-personal-runtime.flush')
}
