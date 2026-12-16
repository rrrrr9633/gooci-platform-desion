import { readFile } from 'node:fs/promises'
import { HttpError, json } from '@gooci/dsh-auth-plugin/http'
import { StoreAccessError } from '@gooci/dsh-storage'
import { AppRegistry } from './registry.mjs'

export const name = 'gooci-apps-host'
export const inject = ['goociAuth', 'goociAccessControl']
export async function apply(ctx) {
  const registry = new AppRegistry(ctx.goociAccessControl)
  const css = await readFile(new URL('./client.css', import.meta.url), 'utf8')
  ctx.provide('goociApps', registry)
  ctx.effect(() => ctx.goociAuth.route('GET', /^\/gooci\/apps(?:\/([a-z][a-z0-9-]*)(?:\/pages\/([a-z][a-z0-9-]*))?)?$/, async ({ principal, response, match }) => {
    try { json(response, 200, match[1] ? await registry.require(principal, match[1], match[2]) : await registry.catalog(principal), { 'cache-control': 'no-store' }) }
    catch (error) { if (error instanceof StoreAccessError) throw new HttpError(error.status, error.code, error.message); throw error }
  }))
  ctx.effect(() => ctx.goociAuth.route('GET', /^\/gooci\/apps\/client\.css$/, ({ response }) => {
    response.writeHead(200, { 'content-type': 'text/css; charset=utf-8', 'cache-control': 'no-store' }); response.end(css)
  }))
}
