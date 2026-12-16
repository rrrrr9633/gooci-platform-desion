import { join, dirname, resolve } from 'node:path'
import { TenantService } from './service.mjs'
import { positiveInteger, json } from '@gooci/dsh-auth-plugin/http'

export const name = 'gooci-multi-tenant'
export const inject = ['goociStore', 'goociAuth', 'goociAccessControl', 'goociAnalytics']
export function apply(ctx, config = {}) {
  const runtimeMode = config.runtimeMode ?? 'single'
  if (!['single', 'process'].includes(runtimeMode)) throw new Error('runtimeMode must be single or process')
  const tenancy = new TenantService(ctx.goociStore, ctx.goociAuth, {
    context: ctx, runtimeMode,
    root: config.runtimeRoot ?? join(ctx.profileContext.home, 'gooci', 'users'),
    harnessRoot: config.harnessRoot ?? resolve(dirname(process.argv[1]), '../../..'),
    maxRuntimes: runtimeMode === 'single' ? positiveInteger(config.maxUserContexts, 128, 'maxUserContexts') : positiveInteger(config.maxRuntimes, 16, 'maxRuntimes'),
    startupTimeoutMs: positiveInteger(config.startupTimeoutMs, 30000, 'startupTimeoutMs'),
  }, ctx.logger)
  ctx.effect(() => ctx.goociAuth.enrollment(input => tenancy.enroll(input)))
  ctx.effect(() => ctx.goociAuth.route('GET', /^\/gooci\/models$/, async ({ principal, response }) => {
    json(response, 200, await tenancy.runtimes.modelCatalog(principal))
  }))
  ctx.effect(() => () => tenancy.close())
  ctx.provide('goociTenancy', tenancy)
}
