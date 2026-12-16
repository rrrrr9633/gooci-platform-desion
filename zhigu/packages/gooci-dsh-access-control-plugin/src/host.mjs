import { AccessControl } from './service.mjs'

export const name = 'gooci-access-control-host'
export const inject = ['goociStore', 'goociAuth', 'agentPresets']
export async function apply(ctx) {
  const access = await AccessControl.open(ctx)
  ctx.provide('goociAccessControl', access)
  ctx.effect(() => access.register())
}
