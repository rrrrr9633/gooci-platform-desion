export const name = 'gooci-native-composition'
export const inject = ['webServer', 'goociAuth', 'goociTenancy']

export function apply(ctx) {
  if (!ctx.profileContext.startedBundles.includes('@deepseek-ai/dsh-web-app')) throw new Error('Install this bundle into a DSH web profile')
  if (!ctx.webServer.goociAuthenticated) throw new Error('The authenticated WebServer provider must replace the original provider')
  // DSH owns application launch, listener lifecycle and frontend composition.
  void ctx.get('loader').await().then(() => {
    if (!ctx.get('webServer')) return
    ctx.goociAuth.bind(ctx.webServer)
    console.log(`dsh web: ${ctx.goociAuth.origin}/`)
  })
}
