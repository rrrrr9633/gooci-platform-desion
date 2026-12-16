import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, writeFile, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { AppRegistry } from '../packages/gooci-dsh-apps-plugin/src/registry.mjs'
import { dashboardApplication } from '../packages/gooci-dsh-dashboard-plugin/src/application.mjs'
import { CAPABILITIES } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { ensureManifest } from '../packages/gooci-dsh-multi-tenant-plugin/src/runtimes.mjs'

const snapshot = (solutions = [], extra = {}) => ({ userId: 'user', tenantId: 'tenant', revision: 1, solutions, ...extra })
const solution = (capabilities, extra = {}) => ({ id: 'solution', available: true, tenantId: 'tenant', manifest: { analytics: {} }, capabilities, ...extra })

test('application catalog derives scoped permissions and supports unrelated plugins and disposal', async () => {
  let current = snapshot()
  const registry = new AppRegistry({ snapshot: async () => current, epoch: 0 })
  const unregister = registry.register(dashboardApplication)
  assert.deepEqual((await registry.catalog({})).items, [])
  await assert.rejects(registry.require({}, 'dashboard'), { code: 'APP_FORBIDDEN', status: 403 })
  current = snapshot([], { tenantAdmin: true })
  assert.deepEqual((await registry.catalog({})).items[0].pages.map(p => p.id), ['sources'])
  current = snapshot([solution(['artifact:view', 'dataset:execute-bound'])])
  const viewer = (await registry.require({}, 'dashboard', 'artifacts')).items[0]
  assert.deepEqual(viewer.pages.map(p => p.id), ['artifacts']); assert.equal(viewer.defaultPage, 'artifacts')
  await assert.rejects(registry.require({}, 'dashboard', 'analysis'), { code: 'APP_FORBIDDEN' })
  current = snapshot([solution(CAPABILITIES)], { bindings: [{ credential: 'PRIVATE' }] })
  const author = (await registry.catalog({})).items[0]
  assert.deepEqual(author.pages.map(p => p.id), ['analysis', 'artifacts']); assert.equal(author.defaultPage, 'analysis')
  assert.doesNotMatch(JSON.stringify(await registry.catalog({})), /PRIVATE|manifest|bindings|capabilities/)
  current = snapshot([solution(['artifact:view']), solution(['dataset:execute-bound']), solution(['artifact:create']), solution(['source:explore', 'dataset:author'])])
  assert.deepEqual((await registry.catalog({})).items, [], 'different solutions cannot combine capabilities')
  current = snapshot([solution(CAPABILITIES, { tenantId: 'other' }), solution(CAPABILITIES, { available: false })])
  assert.deepEqual((await registry.catalog({})).items, [], 'other tenants and revoked dependencies do not create entries')
  // A future report application does not require changing the registry or dashboard.
  const removeReport = registry.register({ id: 'reports', name: 'AI 报表', description: '查看报表', pages: [{ id: 'list', label: '报表列表' }], access: s => ({ pages: s.reports ? ['list'] : [] }) })
  current = snapshot([], { reports: true })
  assert.deepEqual((await registry.catalog({})).items.map(a => a.id), ['reports'])
  assert.throws(() => registry.register(dashboardApplication), /already registered/)
  removeReport(); unregister()
  current = snapshot([solution(CAPABILITIES)], { platform: true })
  assert.deepEqual((await registry.catalog({})).items, [], 'disposed host registrations disappear even for administrators')
})

test('existing managed profiles gain the apps package without allowing unrelated manifest edits', async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-apps-migration-')), filename = join(home, 'package.json')
  const previous = { name: 'gooci-personal-dsh', private: true, dependencies: { '@gooci/dsh-access-control-plugin': 'link:access', '@gooci/dsh-dashboard-plugin': 'link:dashboard' } }
  const next = { ...previous, dependencies: { ...previous.dependencies, '@gooci/dsh-apps-plugin': 'link:apps' } }
  try {
    await writeFile(filename, JSON.stringify(previous)); await ensureManifest(filename, next)
    assert.deepEqual(JSON.parse(await readFile(filename, 'utf8')), next)
    await writeFile(filename, JSON.stringify({ ...previous, dependencies: { ...previous.dependencies, 'untrusted-package': '*' } }))
    await assert.rejects(ensureManifest(filename, next), /administrator review/)
  } finally { await rm(home, { recursive: true, force: true }) }
})
