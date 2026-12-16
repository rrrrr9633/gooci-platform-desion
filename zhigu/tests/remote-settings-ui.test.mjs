import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir, networkInterfaces } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { apply } from '../packages/gooci-dsh-ui-plugin/src/index.mjs'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'

test('remote settings capability requires a server-authenticated platform administrator', () => {
  for (const principal of [undefined, { role: 'user' }, { role: 'user', tenantAdmin: true }, { role: 'superadmin', integration: { clientId: 'aios' } }, { role: 'superadmin' }]) {
    let inject
    apply({ get: () => principal, on: (event, handler) => { assert.equal(event, 'webserver/index-inject'); inject = handler } })
    const rows = []; inject(rows)
    const transport = rows.find(row => row.name === '__DSH_TRANSPORT__')
    assert.equal(transport?.value.ownsHost === true, principal?.role === 'superadmin' && !principal.integration)
  }
})

test('LAN HTTP administrator edits native model settings, persists them across reload/restart, and members remain denied', { timeout: 90000 }, async t => {
  const address = Object.values(networkInterfaces()).flat().find(row => row.family === 'IPv4' && !row.internal)?.address
  if (!address) { t.skip('Requires a non-loopback IPv4 interface'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-remote-settings-'))
  const password = 'remote-settings-test-password'
  let app, browser
  try {
    const start = () => startApp(home, { GOOCI_ADMIN_PASSWORD: password }, [], { host: address })
    app = await start()
    let admin = client(app)
    const login = await admin.request('/auth/login', 'POST', { username: 'admin', password })
    assert.equal(login.status, 200)
    const member = (await admin.request('/admin/api/users', 'POST', { username: 'remote-member', password })).body.user
    const user = client(app)
    assert.equal((await user.request('/auth/login', 'POST', { username: 'remote-member', password, tenantId: member.tenantId })).status, 200)
    assert.doesNotMatch((await user.request('/')).text, /"ownsHost":true/)
    for (const method of ['settings/update', 'settings/replace', 'settings/mutate']) {
      assert.equal((await rpc(user, method, { ns: 'llm-deepseek', patch: {}, section: {}, ops: [] })).ok, false)
    }
    assert.equal((await rpc(user, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FORBIDDEN' })).ok, false)
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_BEFORE_REMOTE_EDIT' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { models: [{ id: 'http-test', name: 'HTTP Test', maxTokens: 128 }] } }))
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' })
    const context = await browser.newContext({ locale: 'zh-CN', viewport: { width: 1440, height: 1000 } })
    const errors = []
    const page = await context.newPage()
    page.on('pageerror', error => errors.push(error.message))
    const authorize = async () => {
      const split = admin.cookie.indexOf('=')
      await context.addCookies([{ name: admin.cookie.slice(0, split), value: admin.cookie.slice(split + 1), url: app.url }])
    }
    await authorize()
    const open = async () => {
      await page.goto(app.url)
      await page.locator('.gooci-logo--sidebar').waitFor()
      await page.getByRole('button', { name: '设置', exact: true }).click()
      await page.getByRole('button', { name: '模型', exact: true }).click()
      const dialog = page.getByRole('dialog', { name: '设置', exact: true })
      await dialog.getByRole('button', { name: '添加模型提供商', exact: true }).waitFor()
      assert.doesNotMatch(await dialog.innerText(), /settings are unavailable/)
      await dialog.getByRole('button', { name: /编辑.*DeepSeek/ }).click()
      await dialog.getByText('自定义设置', { exact: true }).click()
      return dialog
    }
    let dialog = await open()
    assert.equal(await page.evaluate(() => isSecureContext), false, 'Must exercise real insecure LAN HTTP')
    assert.equal(await page.evaluate(() => window.__DSH_TRANSPORT__?.ownsHost), true)
    await dialog.getByLabel('API 密钥', { exact: true }).fill('FAKE_AFTER_REMOTE_EDIT')
    await dialog.getByLabel('API 地址', { exact: true }).fill('http://127.0.0.1:54321')
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await dialog.getByRole('status').filter({ hasText: '已保存' }).waitFor()
    const configured = async () => success(await rpc(admin, 'settings/describe')).namespaces.find(row => row.ns === 'llm-deepseek')
    assert.equal((await configured()).value.baseURL, 'http://127.0.0.1:54321')
    const credentials = success(await rpc(admin, 'credentials/describe', { refs: ['DEEPSEEK_API_KEY'] }))
    assert.equal(credentials.DEEPSEEK_API_KEY.configured, true)
    assert.doesNotMatch(JSON.stringify(credentials), /FAKE_AFTER_REMOTE_EDIT/)
    const stored = await readFile(join(home, 'gooci/users', login.body.user.userId, 'dsh/.credentials.yaml'), 'utf8')
    assert.match(stored, /FAKE_AFTER_REMOTE_EDIT/)
    assert.doesNotMatch(stored, /FAKE_BEFORE_REMOTE_EDIT/)
    dialog = await open()
    assert.equal(await dialog.getByLabel('API 地址', { exact: true }).inputValue(), 'http://127.0.0.1:54321')
    await page.goto('about:blank')
    await app.close(); app = await start(); admin = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    await authorize(); dialog = await open()
    assert.equal(await dialog.getByLabel('API 地址', { exact: true }).inputValue(), 'http://127.0.0.1:54321')
    assert.deepEqual(errors, [])
  } finally { await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true }) }
})
