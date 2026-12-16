import { join } from 'node:path'
import { SqliteStore } from './store.mjs'

export const name = 'gooci-storage-sqlite'
/** Publish the same async port a future PostgreSQL provider will implement. */
export async function apply(ctx, config = {}) {
  const filename = config.filename ?? join(ctx.profileContext.home, 'gooci', 'gooci.sqlite')
  const store = await SqliteStore.open(filename)
  ctx.effect(() => () => store.close())
  ctx.provide('goociStore', store)
  ctx.provide('goociAnalyticsStore', store.analytics)
}
