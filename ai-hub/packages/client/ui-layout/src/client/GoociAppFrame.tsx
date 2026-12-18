/** Managed workbench reads the live customer-visible catalog; standalone keeps the full rail. */
import { useEffect, useState } from 'react'
import { AppFrame } from './AppFrame.tsx'
import type { AppFrameProps } from './AppFrame.tsx'
import { readEmployeeCatalog, sameEmployeeCatalog } from './employee-catalog.ts'
import type { EmployeeCatalog } from './employee-catalog.ts'

const REFRESH_MS = 8_000

/** Absent catalog is the stock GUI. Do not start empty-managed or AI中台 disappears. */
export function GoociAppFrame(props: AppFrameProps) {
  // The tenant plugin owns its catalog and permissions; standalone and classic
  // deployments keep the existing employee catalog negotiation.
  const tenantCatalog = typeof document !== 'undefined' && (
    document.querySelector('meta[name="gooci-catalog"][content="tenant"]') !== null
    || document.documentElement.dataset.goociCatalog === 'tenant'
  )
  const [catalog, setCatalog] = useState<EmployeeCatalog>({ kind: 'standalone' })
  const [mode, setMode] = useState<'managed' | 'standalone' | 'denied'>()
  useEffect(() => {
    const frame = document.getElementById('workbench-main')
    if (!frame || !mode) return
    frame.setAttribute('data-workspace-mode', mode)
    document.dispatchEvent(new Event('gooci:workspace-mode'))
    return () => frame.removeAttribute('data-workspace-mode')
  }, [mode])
  useEffect(() => {
    if (tenantCatalog) {
      setMode('standalone')
      return
    }
    let cancelled = false
    let standalone = false
    let incoming: AbortController | undefined
    const load = async () => {
      if (standalone) return
      incoming?.abort()
      const ac = new AbortController()
      incoming = ac
      try {
        let denied = false
        const next = await readEmployeeCatalog(async (input, init) => {
          const response = await fetch(input, init)
          denied = response.status === 401 || response.status === 403
            || (!response.ok && response.headers.get('X-Gooci-Catalog') === '1')
          return response
        }, ac.signal)
        if (cancelled || ac.signal.aborted) return
        standalone = !denied && next.kind === 'standalone'
        setMode(denied ? 'denied' : next.kind)
        setCatalog(current => sameEmployeeCatalog(current, next) ? current : next)
      } catch {
        if (cancelled || ac.signal.aborted) return
        setMode('denied')
        setCatalog(current => current.kind === 'standalone' ? current : { kind: 'standalone' })
      }
    }
    void load()
    const onShow = () => { if (document.visibilityState === 'visible') void load() }
    window.addEventListener('focus', onShow)
    document.addEventListener('visibilitychange', onShow)
    const timer = window.setInterval(() => { void load() }, REFRESH_MS)
    return () => {
      cancelled = true
      incoming?.abort()
      window.removeEventListener('focus', onShow)
      document.removeEventListener('visibilitychange', onShow)
      window.clearInterval(timer)
    }
  }, [tenantCatalog])
  if (tenantCatalog) return <AppFrame {...props} managedAccess={false} allowedModuleIds={[]} />
  const managed = catalog.kind === 'managed'
  return <AppFrame {...props} managedAccess={managed} {...(managed ? { allowedModuleIds: catalog.modules } : {})} />
}
