import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('login uses a themed keyboard-accessible tenant menu and keeps both modes aligned', { timeout: 45000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) }
  catch { t.skip('Requires local Chrome and DSH web browser dependencies'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-login-ui-')), password = 'login-ui-fixture-password'
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app)
    await admin.request('/auth/login', 'POST', { username: 'admin', password })
    const tenantId = (await admin.request('/gooci/rbac/commands/tenant.create', 'POST', { name: 'lowcode' })).body.tenantId
    browser = await chromium.launch({ headless: true, executablePath })
    const page = await browser.newPage({ locale: 'zh-CN', reducedMotion: 'reduce', viewport: { width: 1440, height: 1000 } })
    const errors = [], submissions = []
    page.on('pageerror', error => errors.push(error.message))
    await page.route('**/auth/login-tenants', route => route.fulfill({ status: 503, contentType: 'application/json', body: '{}' }))
    await page.route('**/auth/login', route => {
      submissions.push(route.request().postDataJSON())
      return route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ message: '账号或密码错误。' }) })
    })
    await page.goto(app.url + '/login')
    const geometry = () => page.evaluate(() => ['.panel', '#login', '#username', '#password', '#submit', '.footer'].map(selector => {
      const rect = document.querySelector(selector).getBoundingClientRect()
      return [rect.x, rect.y, rect.width, rect.height].map(value => Math.round(value * 100) / 100)
    }))
    const platform = page.getByRole('button', { name: '超级管理员', exact: true }), member = page.getByRole('button', { name: '租户账号', exact: true })
    const submit = page.getByRole('button', { name: '登录', exact: true })
    await page.getByRole('alert').getByText('租户列表加载失败，请重试。', { exact: true }).waitFor()
    const failedGeometry = await geometry()
    await platform.click()
    assert.deepEqual(await geometry(), failedGeometry)
    assert.equal(await submit.isEnabled(), true, 'Platform login remains available when the tenant catalog fails')
    await member.click()
    assert.deepEqual(await geometry(), failedGeometry)
    await page.unroute('**/auth/login-tenants')
    await page.getByRole('button', { name: '重新加载租户', exact: true }).click()
    await page.waitForFunction(() => !document.querySelector('#tenant-trigger').disabled)
    const combo = page.getByRole('combobox', { name: '租户', exact: true }), menu = page.getByRole('listbox', { name: '租户', exact: true })
    assert.equal(await page.locator('select').count(), 0, 'The tenant popup is themed instead of using the OS select menu')
    await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true })
    for (const viewport of [{ width: 1440, height: 1000 }, { width: 390, height: 844 }]) {
      await page.setViewportSize(viewport)
      const before = await geometry()
      await platform.click()
      assert.deepEqual(await geometry(), before)
      assert.equal(await page.getByRole('textbox', { name: '登录范围', exact: true }).inputValue(), '平台管理')
      await page.screenshot({ path: join(pluginRoot, `.artifacts/ui/login-platform-${viewport.width}.png`), fullPage: true })
      await member.click()
      assert.deepEqual(await geometry(), before)
      await combo.click(); await menu.waitFor()
      assert.deepEqual(await geometry(), before, 'Opening the menu does not resize the form')
      const bounds = await menu.boundingBox()
      assert.ok(bounds.x >= 0 && bounds.x + bounds.width <= viewport.width && bounds.y >= 0 && bounds.y + bounds.height <= viewport.height)
      await page.screenshot({ path: join(pluginRoot, `.artifacts/ui/login-tenant-menu-${viewport.width}.png`), fullPage: true })
      await page.getByRole('heading', { name: '登录你的工作空间', exact: true }).click()
      await menu.waitFor({ state: 'hidden' })
    }
    await page.setViewportSize({ width: 1440, height: 1000 })
    await page.getByRole('textbox', { name: '账号', exact: true }).fill('lowcode001')
    await page.getByRole('textbox', { name: '密码', exact: true }).fill(password)
    const before = await geometry()
    await submit.click()
    await page.getByRole('alert').getByText('请选择租户。', { exact: true }).waitFor()
    assert.equal(submissions.length, 0)
    assert.deepEqual(await geometry(), before)
    await combo.press('ArrowDown'); await menu.waitFor()
    await combo.press('End')
    assert.equal(await combo.getAttribute('aria-activedescendant'), await menu.getByRole('option').last().getAttribute('id'))
    await combo.press('Escape'); await menu.waitFor({ state: 'hidden' })
    assert.equal(await page.locator('input[name="tenantId"]').inputValue(), '')
    await combo.press('l'); await menu.waitFor(); await combo.press('Enter')
    await menu.waitFor({ state: 'hidden' })
    assert.equal(await page.locator('input[name="tenantId"]').inputValue(), tenantId)
    await combo.press('Enter')
    assert.equal(await menu.getByRole('option', { name: 'lowcode', exact: true }).getAttribute('aria-selected'), 'true')
    await combo.press('Tab'); await menu.waitFor({ state: 'hidden' })
    assert.equal(await page.getByRole('textbox', { name: '账号', exact: true }).evaluate(node => node === document.activeElement), true)
    await combo.click()
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/login-tenant-menu-dark.png'), fullPage: true })
    await combo.press('Escape')
    await submit.click(); await page.getByRole('alert').getByText('账号或密码错误。', { exact: true }).waitFor()
    assert.deepEqual(submissions[0], { username: 'lowcode001', password, tenantId })
    await platform.click()
    assert.deepEqual(await geometry(), before)
    await page.getByRole('textbox', { name: '账号', exact: true }).fill('admin')
    await page.getByRole('textbox', { name: '密码', exact: true }).fill(password)
    await submit.click(); await page.getByRole('alert').getByText('账号或密码错误。', { exact: true }).waitFor()
    assert.deepEqual(submissions[1], { username: 'admin', password })
    await member.click()
    assert.equal(await page.locator('input[name="tenantId"]').inputValue(), tenantId, 'Switching modes preserves the tenant choice')
    assert.deepEqual(await geometry(), before)
    assert.equal(errors.length, 0, errors.join('\n'))
  } finally { await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true }) }
})
