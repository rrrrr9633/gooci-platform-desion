import { readFileSync } from 'node:fs'

// Keep the supplied artwork unchanged. Its alpha channel becomes a mask in
// the native text color, so the white wordmark also works in light themes.
export const brandStyles = `
.gooci-logo{display:block;flex:none;background:currentColor;color:var(--dsw-alias-label-primary,#151517);width:var(--gooci-logo-width,248px);aspect-ratio:311/41;-webkit-mask:url('/assets/logo-gooci.png') left center/auto 100% no-repeat;mask:url('/assets/logo-gooci.png') left center/auto 100% no-repeat}
.gooci-logo--sidebar{--gooci-logo-width:144px}
/* Hide the mark's layout box beside the expanded wordmark; the rail keeps it. */
span:has(> [data-slot="sidebar.brand.mark"] .gooci-logo--mark):has(+ span .gooci-logo--sidebar){display:none}
.gooci-logo--hero{--gooci-logo-width:198px;animation:none!important}
/* DSH renders the headline and preview badge immediately after the brand slot. */
span:has(.gooci-logo--hero) + span{display:none}
.gooci-logo--admin{--gooci-logo-width:182px}
.gooci-settings-launcher{flex:1;min-width:0;display:flex;flex-direction:column;width:100%}
.gooci-sidebar-action{display:flex;align-items:center;gap:8px;width:100%;height:42px;margin:0;padding:0 10px 0 8px;box-sizing:border-box;border:0;border-radius:var(--dsw-radius-md);background:transparent;color:var(--dsw-alias-label-primary);font:inherit;font-size:14px;line-height:22px;cursor:pointer;overflow:hidden}
.gooci-sidebar-action:hover{background:var(--dsw-alias-interactive-bg-hover)}
.gooci-sidebar-action svg{flex:none}
.gooci-sidebar-action-label{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
[data-wide="false"]>.gooci-sidebar-action{width:36px;height:36px;padding:0;gap:0;justify-content:center}
.gooci-sidebar-account{display:flex;align-items:center;gap:8px;min-width:0;margin-top:8px;padding:10px 6px 2px;border-top:.5px solid var(--dsw-alias-border-l2);box-sizing:border-box}
.gooci-account-menu{flex:1;min-width:0}
.gooci-sidebar-account .gooci-sidebar-account-trigger{width:100%;height:42px;justify-content:flex-start;gap:10px;padding:4px;text-align:left}
.gooci-sidebar-account-trigger .gooci-sidebar-user{flex:1}
.gooci-sidebar-account[data-wide="false"] .gooci-account-menu{flex:none;width:36px}
.gooci-sidebar-account[data-wide="false"] .gooci-sidebar-account-trigger{width:36px;height:36px;justify-content:center;padding:0}
.gooci-sidebar-avatar{display:flex;align-items:center;justify-content:center;flex:none;width:28px;height:28px;border-radius:50%;background:var(--dsw-alias-interactive-bg-hover);color:var(--dsw-alias-label-secondary)}
.gooci-sidebar-user{display:flex;flex-direction:column;gap:2px;min-width:0}
.gooci-sidebar-username{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:13px;line-height:18px}
.gooci-sidebar-role{font-size:11px;line-height:16px;color:var(--dsw-alias-label-tertiary)}
.gooci-sidebar-account .gooci-sidebar-logout{flex:none;width:32px;height:32px;padding:0}
.gooci-sidebar-account[data-wide="false"]{justify-content:center;padding:8px 0 0}
.gooci-sidebar-account[data-wide="false"] .gooci-sidebar-logout{width:36px;height:36px}
`

const faviconSvg = readFileSync(new URL('../assets/favicon-gooci.svg', import.meta.url))
export const brandAssets = [
  ['/favicon.ico', ['image/vnd.microsoft.icon', readFileSync(new URL('../assets/favicon.ico', import.meta.url))]],
  ['/favicon.svg', ['image/svg+xml', faviconSvg]],
  ['/favicon-dark.svg', ['image/svg+xml', faviconSvg]],
  ['/assets/favicon-gooci.svg', ['image/svg+xml', faviconSvg]],
  ['/assets/logo-gooci.png', ['image/png', readFileSync(new URL('../assets/logo-gooci.png', import.meta.url))]],
  ['/assets/gooci-brand.css', ['text/css', brandStyles]],
  ['/assets/gooci-users.css', ['text/css', readFileSync(new URL('../assets/users-panel.css', import.meta.url), 'utf8')]],
]

export const brandStylesheet = '<link rel="stylesheet" href="/assets/gooci-brand.css">'
export const faviconLinks = '<link rel="icon" type="image/vnd.microsoft.icon" href="/favicon.ico"><link rel="icon" type="image/svg+xml" sizes="any" href="/assets/favicon-gooci.svg">'
export const usersStylesheet = '<link rel="stylesheet" href="/assets/gooci-users.css">'
export const brandMarkup = (variant = '') => `<span class="gooci-logo${variant ? ` gooci-logo--${variant}` : ''}" role="img" aria-label="Gooci AIOS"></span>`
