import { StoreAccessError } from '@gooci/dsh-storage'

const identifier = value => typeof value === 'string' && /^[a-z][a-z0-9-]{0,63}$/.test(value)
const label = value => typeof value === 'string' && value.trim().length > 0 && value.length <= 240

/** Deployment-owned applications. Resolvers must use the supplied current authority snapshot,
 * keep capabilities within their solution scope, and return only declared page IDs.
 * Registration is lifecycle-bound; a disposed plugin no longer appears in the catalog.
 */
export class AppRegistry {
  constructor(authority) { this.authority = authority; this.entries = new Map(); this.revision = 0 }
  register(definition) {
    const { id, name, description, pages, access, order = 0 } = definition
    if (!identifier(id) || !label(name) || !label(description) || !Number.isFinite(order) || typeof access !== 'function' || !Array.isArray(pages) || !pages.length ||
      pages.some(p => !identifier(p.id) || !label(p.label)) || new Set(pages.map(p => p.id)).size !== pages.length) throw new Error('Invalid application registration')
    if (this.entries.has(id)) throw new Error(`Application already registered: ${id}`)
    const entry = { id, name, description, order, access, pages: pages.map(({ id, label }) => ({ id, label })) }
    this.entries.set(id, entry); this.revision++
    return () => { if (this.entries.get(id) === entry) { this.entries.delete(id); this.revision++ } }
  }
  async catalog(principal) {
    const snapshot = await this.authority.snapshot(principal), items = []
    for (const entry of this.entries.values()) {
      const allowed = entry.access(snapshot)
      if (!allowed || !Array.isArray(allowed.pages)) continue
      if (allowed.pages.some(id => !entry.pages.some(p => p.id === id))) throw new Error(`Undeclared application page: ${entry.id}`)
      const pages = entry.pages.filter(p => allowed.pages.includes(p.id))
      if (!pages.length) continue
      const defaultPage = pages.some(p => p.id === allowed.defaultPage) ? allowed.defaultPage : pages[0].id
      // Never serialize the authority snapshot, resolver, manifests or connection credentials.
      items.push({ id: entry.id, name: entry.name, description: entry.description, order: entry.order, pages, defaultPage })
    }
    return { tenantId: snapshot.tenantId, userId: snapshot.userId, revision: `${snapshot.revision}:${this.authority.epoch}:${this.revision}`,
      items: items.sort((a, b) => a.order - b.order || a.id.localeCompare(b.id)) }
  }
  async require(principal, id, pageId) {
    const catalog = await this.catalog(principal), app = catalog.items.find(app => app.id === id)
    if (!app || pageId && !app.pages.some(page => page.id === pageId)) throw new StoreAccessError('APP_FORBIDDEN', '当前账号没有此应用或页面的使用权限。', 403)
    return { ...catalog, items: [app] }
  }
}
