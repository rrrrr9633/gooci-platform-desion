export const name = 'gooci-resource-policy'
export const inject = ['tools', 'agentPresets', 'agents']
export function apply(ctx) {
  const runtime = ctx.get('goociAccess')
  if (!runtime) throw new Error('The tenant runtime must provide its trusted authorization context')
  runtime.install(ctx)
}
