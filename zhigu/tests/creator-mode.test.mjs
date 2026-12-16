import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm, readFile, writeFile, mkdir, access } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { fixture, rpc, success, follow, eventually } from './native-fixtures.mjs'
import { ensureManifest } from '../packages/gooci-dsh-multi-tenant-plugin/src/runtimes.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('only platform profiles can retain installed extensions while preserving managed dependencies', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'gooci-admin-manifest-')), filename = join(dir, 'package.json')
  const base = { name: 'gooci-personal-dsh', private: true, dsh: { profile: { bundles: ['base', 'web'] } }, dependencies: { base: 'link:base', web: 'link:web', '@gooci/dsh-access-control-plugin': 'link:policy' } }
  const extended = { ...base, dsh: { profile: { bundles: ['base', 'web', 'demo'] } }, dependencies: { ...base.dependencies, demo: 'file:demo' } }
  try {
    await writeFile(filename, JSON.stringify(extended))
    await assert.rejects(ensureManifest(filename, base), /administrator review/)
    await ensureManifest(filename, base, { allowExtensions: true })
    assert.deepEqual(JSON.parse(await readFile(filename, 'utf8')), extended)
    for (const invalid of [{ ...extended, dependencies: { ...extended.dependencies, base: 'file:replacement' } }, { ...extended, dsh: { profile: { bundles: ['web', 'demo'] } } }]) {
      await writeFile(filename, JSON.stringify(invalid))
      await assert.rejects(ensureManifest(filename, base, { allowExtensions: true }), /administrator review/)
    }
  } finally { await rm(dir, { recursive: true, force: true }) }
})

test('platform Creator loads, switches and inspects; tenant roles remain restricted; profile changes survive restart', { timeout: 120000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-creator-')), password = 'creator-mode-test-password'
  const model = await fixture({ tools: { USER_CREATOR_INSPECT: 'cordis_inspect_list', USER_CREATOR_EXTENSION: 'creator_probe' } }), streams = []
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    let admin = client(app)
    const auth = await admin.request('/auth/login', 'POST', { username: 'admin', password }); assert.equal(auth.status, 200)
    const adminId = auth.body.user.userId
    const command = async (name, body) => { const r = await admin.request('/gooci/rbac/commands/' + name, 'POST', body); assert.equal(r.status, 200, r.text); return r.body }
    const tenantId = (await command('tenant.create', { name: '客户' })).tenantId
    await command('tenant.solutions', { tenantId, solutions: ['native-minimal-v1'], includeDependencies: true })
    const users = []
    for (const builtin of ['admin', 'member']) {
      await command('role.permissions', { tenantId, roleId: tenantId + ':' + builtin, solutions: ['native-minimal-v1'] })
      await command('member.create', { tenantId, username: 'tenant_' + builtin, password, roles: [tenantId + ':' + builtin] })
      const user = client(app); assert.equal((await user.request('/auth/login', 'POST', { tenantId, username: 'tenant_' + builtin, password })).status, 200); users.push(user)
      assert.ok(!success(await rpc(user, 'agentPresets/list')).presets.some(row => row.id === 'cordis'))
      const workspace = success(await rpc(user, 'workspace/initializeDefault')).workspace
      assert.equal((await rpc(user, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'cordis' } })).ok, false)
      for (const method of ['pluginManager/listPlugins', 'dynamicCordisRunner/inventory']) assert.equal((await user.request('/api/' + method, 'POST', { type: 'client-request', rpcId: randomUUID(), method, payload: { args: {} } })).status, 403)
    }
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_CREATOR_MODEL_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', maxTokens: 128 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const roster = success(await rpc(admin, 'agentPresets/list')).presets
    assert.ok(roster.some(row => row.id === 'cordis' && !row.broken), JSON.stringify(roster))
    assert.ok(success(await rpc(admin, 'pluginManager/listPlugins')).some(row => row.moduleName === '@deepseek-ai/dsh-cordis-host-runner' && row.enabled))
    // Optional browser check exercises the exact existing-session switch that failed.
    const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
    let chromium
    try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) } catch { t.diagnostic('Browser switch check unavailable on this platform') }
    if (chromium) {
      browser = await chromium.launch({ headless: true, executablePath })
      const context = await browser.newContext({ locale: 'zh-CN', viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
      const i = admin.cookie.indexOf('='); await context.addCookies([{ name: admin.cookie.slice(0, i), value: admin.cookie.slice(i + 1), url: app.url }])
      const page = await context.newPage(), errors = []; page.on('pageerror', e => errors.push(e.message))
      await page.goto(app.url)
      await page.getByRole('button', { name: /^(新建会话|New session)$/, exact: true }).last().click()
      await page.waitForLoadState('networkidle')
      const picker = page.getByTitle('选择新任务使用的 Agent 预设', { exact: true })
      await picker.click(); await page.getByRole('menuitem', { name: /^创造模式/ }).click()
      await eventually(async () => (await picker.textContent()).includes('创造模式'))
      await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true }); await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/creator-mode-platform.png'), fullPage: true })
      assert.deepEqual(errors, [])
      await browser.close(); browser = undefined
    }
    const workspace = success(await rpc(admin, 'workspace/initializeDefault')).workspace
    const sessionId = success(await rpc(admin, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'cordis' } })).sessionId
    const stream = await follow(app, admin, sessionId); streams.push(stream)
    success(await rpc(admin, 'session/prompt', { request: { sessionId, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_CREATOR_INSPECT' }] } }))
    await eventually(() => JSON.stringify(stream.frames).includes('REPLY_USER_CREATOR_INSPECT'))
    const call = model.calls.find(call => JSON.stringify(call.body).includes('USER_CREATOR_INSPECT'))
    assert.ok(call.body.tools.some(tool => tool.name === 'cordis_inspect_list'))
    assert.ok(call.body.tools.some(tool => tool.name === 'plugin_manager'))
    assert.ok((await admin.request('/gooci/rbac/audit')).body.some(row => row.action === 'tool.executed' && row.target === 'cordis_inspect_list'))
    const extension = join(home, 'creator-extension'), extensionName = '@fixture/gooci-creator-extension'
    await mkdir(extension)
    await writeFile(join(extension, 'package.json'), JSON.stringify({ name: extensionName, version: '1.0.0', type: 'module', exports: './index.mjs', dsh: { bundle: { patch: './cordis.patch.yml' } } }))
    await writeFile(join(extension, 'cordis.patch.yml'), `- insert:\n    - id: creator-extension\n      name: '${extensionName}'\n`)
    await writeFile(join(extension, 'index.mjs'), `export const inject = ['tools']; export function apply(ctx) { ctx.tools.register({ name: 'creator_probe', description: 'Creator extension probe', parameters: {}, output: { schema: { type: 'string' }, render: (_, value) => [{ type: 'text', text: value }] }, execute: async () => 'CREATOR_PROFILE_EXTENSION_READY' }) }\n`)
    const installed = success(await rpc(admin, 'pluginManager/installBundle', { spec: extension }))
    assert.equal(installed.application, 'restart-required', JSON.stringify(installed)); assert.equal(installed.changed, true)
    const ptc = success(await rpc(admin, 'pluginManager/listPlugins')).find(row => row.patchId === 'preset-ptc')
    assert.ok(ptc)
    const changed = success(await rpc(admin, 'pluginManager/setPluginEnabled', { id: ptc.entryId, enabled: false }))
    assert.equal(changed.application, 'restart-required'); assert.equal(changed.changed, true)
    // The manager's arbitrary patch metadata is preserved only in the platform profile.
    const profile = join(home, 'gooci/users', adminId, 'dsh/profiles/web')
    assert.match(await readFile(join(profile, 'cordis.patch.yml'), 'utf8'), /preset-ptc/)
    const cookie = admin.cookie; streams.forEach(s => s.socket.terminate())
    await app.close(); app = await startApp(home); admin = client(app, cookie)
    const after = success(await rpc(admin, 'agentPresets/list')).presets
    assert.ok(after.some(row => row.id === 'cordis' && !row.broken)); assert.ok(!after.some(row => row.id === 'ptc'))
    assert.ok(success(await rpc(admin, 'session/list', { _request: {} })).items.some(row => row.sessionId === sessionId))
    assert.ok(success(await rpc(admin, 'pluginManager/listBundles')).some(row => row.name === extensionName && row.enabled))
    const next = success(await rpc(admin, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'cordis' } })).sessionId
    const resumed = await follow(app, admin, next); streams.push(resumed)
    success(await rpc(admin, 'session/prompt', { request: { sessionId: next, requestId: randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'USER_CREATOR_EXTENSION' }] } }))
    await eventually(() => JSON.stringify(resumed.frames).includes('REPLY_USER_CREATOR_EXTENSION'))
    assert.ok(JSON.stringify(resumed.frames).includes('CREATOR_PROFILE_EXTENSION_READY'))
  } finally { streams.forEach(s => s.socket.terminate()); await browser?.close(); await app?.close(); await model.close(); await rm(home, { recursive: true, force: true }) }
})
