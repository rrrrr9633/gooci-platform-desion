import test from 'node:test'
import assert from 'node:assert/strict'
import { Context } from '@deepseek-ai/cordis'
import Loader from '@deepseek-ai/cordis-plugin-loader'
import Projections from '@deepseek-ai/dsh-session-projection'
import GovernedPresets from './src/presets.mjs'

test('authorized solution activates in the upstream registry and is hidden after withdrawal', async t => {
  const ctx = new Context()
  t.after(() => ctx.fiber.dispose())
  await ctx.plugin(Loader).await()
  await ctx.plugin(Projections).await()
  const solution = { id: 'one', name: 'one', version: 1, available: true,
    manifest: { preset: 'p', snapshots: { p: { config: { presetId: 'test' } } }, mcps: [] } }
  const snapshot = { solutions: [solution], resources: [], bindings: [], tenantId: 'sample' }
  ctx.provide('goociAccess')
  ctx.set('goociAccess', { snapshot, refresh: async () => snapshot, solution: () => solution, principal: {} })
  const registry = new GovernedPresets(ctx.extend({ baseUrl: import.meta.url }), { default: 'test' })
  await registry.register({ id: 'test', plugins: [
    { id: 'example', name: '@deepseek-ai/cordis-plugin-group', group: true, config: [] },
  ] })
  assert.deepEqual(await registry.resolve('gooci:one'), { id: 'gooci:one' })
  assert.deepEqual((await registry.list()).map(p => p.id), ['gooci:one'])
  assert.deepEqual(registry.inspectCompositions().map(p => p.id), ['gooci:one'])
  solution.available = false
  assert.deepEqual(await registry.list(), [])
})
