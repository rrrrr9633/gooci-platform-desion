import { bootstrapAdmin } from './bootstrap.mjs'
import { AuthService } from './service.mjs'

export const name = 'gooci-auth'
export const inject = ['goociStore']
/** Keep identity and HTTP admission independent of workspace business rules. */
export async function apply(ctx, config = {}) {
  const auth = new AuthService(ctx.goociStore, config, ctx.logger)
  await bootstrapAdmin(auth.store, { username: process.env.GOOCI_ADMIN_USERNAME ?? 'admin', password: process.env.GOOCI_ADMIN_PASSWORD })
  ctx.effect(() => () => auth.close())
  ctx.provide('goociAuth', auth)
}
