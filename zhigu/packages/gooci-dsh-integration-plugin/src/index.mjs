import { IntegrationService } from './service.mjs'

export const name = 'gooci-integration'
export const inject = ['goociStore', 'goociAuth', 'goociAccessControl']
export async function apply(ctx, config = {}) {
  const service = await IntegrationService.open(ctx, config)
  ctx.goociAuth.integration = service
  ctx.goociAccessControl.integration = service
  ctx.provide('goociIntegration', service)
  ctx.effect(() => service.register())
  ctx.effect(() => () => { delete ctx.goociAuth.integration; delete ctx.goociAccessControl.integration; service.close() })
}
