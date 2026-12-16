import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { rpc, success } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'

test('preview notice never mounts with fresh or stale home preferences, delayed identity, reload or restart', { timeout: 90000 }, async () => {
  const home = await mkdtemp(join(tmpdir(), 'gooci-preview-policy-')), password = 'preview-policy-test-password'
  let app, browser, context
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    let admin = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    const welcomeVersion = async () => success(await rpc(admin, 'settings/describe')).namespaces.find(row => row.ns === 'ui-settings-general').value.welcomeNoticeVersion
    assert.equal(await welcomeVersion(), undefined, 'Fresh home has no acknowledgement')
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' })
    const errors = []
    const open = async () => {
      context = await browser.newContext({ locale: 'zh-CN' })
      await context.addInitScript(() => {
        window.previewNoticeMounted = false
        new MutationObserver(records => {
          for (const record of records) for (const node of record.addedNodes) {
            if (/预览版说明|Preview Notice/.test(node.textContent ?? '')) window.previewNoticeMounted = true
          }
        }).observe(document, { subtree: true, childList: true })
      })
      const split = admin.cookie.indexOf('=')
      await context.addCookies([{ name: admin.cookie.slice(0, split), value: admin.cookie.slice(split + 1), url: app.url }])
      const page = await context.newPage()
      page.on('pageerror', error => errors.push(error.message))
      // The UI policy must already be installed while identity is pending.
      await page.route('**/auth/me', async route => { await new Promise(resolve => setTimeout(resolve, 300)); await route.continue() })
      await page.goto(app.url)
      return page
    }
    const assertSkipped = async page => {
      await page.locator('.gooci-logo--sidebar').waitFor()
      assert.equal(await page.getByRole('dialog', { name: '预览版说明', exact: true }).count(), 0)
      assert.equal(await page.evaluate(() => window.previewNoticeMounted), false, 'Notice must never flash during initialization')
    }
    let page = await open()
    // Completing the skipped step must still permit the real credential step.
    const credentials = page.getByRole('dialog', { name: '添加一个 API Key 开始使用', exact: true })
    await credentials.waitFor()
    await assertSkipped(page)
    await credentials.getByRole('button', { name: '稍后配置', exact: true }).click()
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    await page.getByRole('region', { name: '配置中心', exact: true }).waitFor()
    assert.equal(await welcomeVersion(), undefined, 'Skipping must not write a fake acknowledgement')
    await context.close()

    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_PREVIEW_TEST_KEY' }))
    success(await rpc(admin, 'settings/mutate', { ns: 'ui-settings-general', ops: [{ op: 'set', path: ['welcomeNoticeVersion'], value: 'outdated-notice-version' }] }))
    page = await open()
    await assertSkipped(page)
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    await page.reload()
    await assertSkipped(page)
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    assert.equal(await page.locator('#root').evaluate(root => root.inert), false, 'No invisible onboarding overlay blocks the page')
    await context.close()

    await app.close()
    app = await startApp(home)
    admin = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    page = await open()
    await assertSkipped(page)
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    assert.equal(await welcomeVersion(), 'outdated-notice-version', 'Restart must not depend on rewriting preferences')
    assert.deepEqual(errors, [])
  } finally { await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true }) }
})
