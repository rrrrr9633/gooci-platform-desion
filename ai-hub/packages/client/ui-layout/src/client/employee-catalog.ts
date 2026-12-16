/** Live customer-visible modules from the Gooci session route. Absent catalog = standalone. */
const CATALOG_HEADER = 'X-Gooci-Catalog'
const MODULE = /^[A-Z][A-Z0-9_]{0,49}$/

export type EmployeeCatalog =
  | { readonly kind: 'standalone' }
  | { readonly kind: 'managed'; readonly modules: readonly string[] }

function modulesOf(value: unknown): readonly string[] | undefined {
  if (value === null || typeof value !== 'object' || !('modules' in value)) return undefined
  const modules = value.modules
  if (!Array.isArray(modules) || !modules.every((module): module is string => typeof module === 'string' && MODULE.test(module))) {
    return undefined
  }
  return [...new Set(modules)]
}

/** GET /gooci/session: catalog header marks managed mode; missing header is the stock GUI. */
export async function readEmployeeCatalog(request: typeof fetch = fetch, signal?: AbortSignal): Promise<EmployeeCatalog> {
  const response = await request('/gooci/session', {
    method: 'GET',
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'error',
    headers: { Accept: 'application/json' },
    ...(signal === undefined ? {} : { signal }),
  })
  if (response.headers.get(CATALOG_HEADER) !== '1') return { kind: 'standalone' }
  // 401/403/404 still send the catalog header. That is "no employee session",
  // not "hide every module" — otherwise the cloud GUI loses AI中台.
  if (!response.ok) return { kind: 'standalone' }
  try {
    return { kind: 'managed', modules: modulesOf(await response.json()) ?? [] }
  } catch {
    return { kind: 'managed', modules: [] }
  }
}

export function sameEmployeeCatalog(left: EmployeeCatalog | undefined, right: EmployeeCatalog): boolean {
  if (left === undefined || left.kind !== right.kind) return false
  if (left.kind === 'standalone' || right.kind === 'standalone') return true
  return left.modules.join('\0') === right.modules.join('\0')
}
