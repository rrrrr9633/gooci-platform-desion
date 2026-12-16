import { brandStylesheet, usersStylesheet, faviconLinks } from './branding.mjs'

/** Browser contribution discovered by DSH client-modules through dsh.client. */
export function apply(ctx) {
  ctx.on('webserver/index-inject', table => {
    table.push({ kind: 'html', placement: 'head', html: brandStylesheet + usersStylesheet + faviconLinks })
    table.push({ kind: 'global', name: '__GOOCI_MODEL_POLICY__', value: { managed: (ctx.get('goociUser')?.role ?? process.env.GOOCI_RUNTIME_ROLE) === 'user' } })
    // Gooci authenticates and isolates the platform administrator on the Host.
    // Use the native transport capability before the settings plugin starts,
    // so its Host-backed forms also work at the configured public HTTP origin.
    // This is UI capability only: every RPC still passes Gooci authorization.
    // Never replace the cookie-free transport installed by the embed carrier.
    const principal = ctx.get('goociUser')
    if (principal?.role === 'superadmin' && !principal.integration) {
      table.push({ kind: 'global', name: '__DSH_TRANSPORT__', value: { ownsHost: true } })
    }
  })
}
