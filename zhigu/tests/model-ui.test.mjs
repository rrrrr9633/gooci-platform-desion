import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { harnessRoot, pluginRoot } from '../scripts/profile.mjs'

test('native browser brands the original shell and separates administrator model controls', { timeout: 90000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try {
    await access(executablePath)
    ;({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright'))
  } catch { t.skip('Native browser smoke requires local Chrome and the DSH web test dependencies'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-model-browser-'))
  const password = 'browser-fixture-password'
  let app, browser
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    // The supplied branding resource is served as binary without changing its bytes.
    const asset = await fetch(app.url + '/assets/logo-gooci.png')
    assert.equal(asset.status, 200)
    assert.equal(asset.headers.get('content-type'), 'image/png')
    assert.deepEqual(Buffer.from(await asset.arrayBuffer()), await readFile(join(pluginRoot, 'packages/gooci-dsh-ui-plugin/assets/logo-gooci.png')))
    const admin = client(app)
    assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    const createdUser = await admin.request('/admin/api/users', 'POST', { username: 'browser-user', password })
    assert.equal(createdUser.status, 201)
    const rpc = async (method, args) => {
      const response = await admin.request('/api/' + method, 'POST', { type: 'client-request', rpcId: randomUUID(), method, payload: { args } })
      assert.equal(response.body.result.ok, true, response.text)
    }
    await rpc('credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'fake-browser-key-no-inference' })
    await rpc('settings/update', { ns: 'llm-deepseek', patch: { models: [
      { id: 'shared-flash', name: '共享 Flash', inputModalities: ['text'] },
      { id: 'shared-pro', name: '共享 Pro', inputModalities: ['text'] },
    ] } })
    await rpc('settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'shared-flash', reasoningEffort: 'off' } })
    browser = await chromium.launch({ headless: true, executablePath })
    const errors = []
    const faviconSvg = await readFile(join(pluginRoot, 'packages/gooci-dsh-ui-plugin/assets/favicon-gooci.svg'), 'utf8')
    const login = async username => {
      const context = await browser.newContext({ locale: 'zh-CN', colorScheme: 'light', reducedMotion: 'reduce', viewport: { width: 1440, height: 1000 } })
      const page = await context.newPage()
      page.on('pageerror', error => errors.push(error.message))
      page.on('response', response => {
        if (['/favicon.ico', '/assets/favicon-gooci.svg'].includes(new URL(response.url()).pathname) && response.status() >= 400) errors.push(`Favicon returned ${response.status()}`)
      })
      await page.goto(app.url + '/login')
      assert.equal(await page.locator('link[rel="icon"]').last().getAttribute('href'), '/assets/favicon-gooci.svg')
      assert.deepEqual(await page.evaluate(async () => {
        const icon = new Image(); icon.src = [...document.querySelectorAll('link[rel="icon"]')].at(-1).href; await icon.decode()
        const fallback = new Image(); fallback.src = '/favicon.ico'; await fallback.decode()
        return [icon.naturalWidth, icon.naturalHeight, fallback.naturalWidth, fallback.naturalHeight]
      }), [64, 64, 64, 64])
      await page.getByRole('img', { name: 'Gooci AIOS', exact: true }).waitFor()
      assert.equal(await page.evaluate(async () => {
        const image = new Image(); image.src = '/assets/logo-gooci.png'; await image.decode()
        return image.naturalWidth === 311 && image.naturalHeight === 41
      }), true)
      const loginColor = await page.locator('.gooci-logo').evaluate(node => getComputedStyle(node).backgroundColor)
      if (username === 'browser-user') {
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-login-light.png'), fullPage: true, animations: 'disabled' })
        await page.emulateMedia({ colorScheme: 'dark' })
        await page.waitForFunction(color => getComputedStyle(document.querySelector('.gooci-logo')).backgroundColor !== color, loginColor)
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-login-dark.png'), fullPage: true, animations: 'disabled' })
        await page.emulateMedia({ colorScheme: 'light' })
      }
      await page.getByRole('textbox', { name: '账号' }).fill(username)
      await page.getByRole('textbox', { name: '密码' }).fill(password)
      if (username === 'admin') await page.getByRole('button', { name: '超级管理员', exact: true }).click()
      else {
        await page.getByRole('combobox', { name: '租户', exact: true }).waitFor()
        await page.getByRole('button', { name: '登录', exact: true }).click()
        assert.equal(page.url(), app.url + '/login', 'Tenant accounts must explicitly select a tenant')
        await page.getByRole('combobox', { name: '租户', exact: true }).click()
        await page.getByRole('option', { name: 'browser-user 的组织', exact: true }).click()
      }
      await page.getByRole('textbox', { name: '密码' }).fill(password)
      await page.getByRole('button', { name: '登录', exact: true }).click()
      await page.waitForFunction(() => document.body.innerText.includes('Failed to load plugins') || document.querySelector('[aria-label="退出登录"]'), {}, { timeout: 20000 })
      assert.doesNotMatch(await page.locator('body').innerText(), /Failed to load plugins/)
      await page.locator('.gooci-logo--sidebar').waitFor()
      assert.equal(await page.locator('link[rel="icon"][href="/assets/favicon-gooci.svg"]').count(), 1)
      const nativeIcons = await page.evaluate(async () => {
        return Promise.all([...document.querySelectorAll('link[rel="icon"][type="image/svg+xml"]')].map(async icon => (await fetch(icon.href, { credentials: 'omit' })).text()))
      })
      assert.ok(nativeIcons.length > 0)
      assert.ok(nativeIcons.every(content => content === faviconSvg), 'Native light/dark icon references use the same Gooci artwork')
      await page.locator('.gooci-logo--hero').waitFor()
      assert.equal(await page.locator('.gooci-logo--hero').evaluate(node => getComputedStyle(node).maskImage.endsWith('/assets/logo-gooci.png")')), true)
      if (username === 'browser-user') {
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-conversation-light.png'), fullPage: true, animations: 'disabled' })
        const ink = await page.locator('.gooci-logo--hero').evaluate(node => getComputedStyle(node).backgroundColor)
        await page.emulateMedia({ colorScheme: 'dark' })
        await page.waitForFunction(color => getComputedStyle(document.querySelector('.gooci-logo--hero')).backgroundColor !== color, ink)
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-conversation-dark.png'), fullPage: true, animations: 'disabled' })
        await page.emulateMedia({ colorScheme: 'light' })
        await page.getByRole('button', { name: /^(收起侧边栏|Collapse sidebar)$/ }).click()
        await page.locator('.gooci-logo--sidebar').waitFor({ state: 'detached' })
        assert.equal(await page.getByRole('button', { name: '配置中心', exact: true }).count(), 0)
        const mark = await page.locator('.gooci-logo--mark').boundingBox()
        assert.ok(Math.abs(mark.width - 24) < 0.1 && Math.abs(mark.height - 24) < 0.1)
        await page.mouse.move(700, 800)
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-sidebar-collapsed.png'), fullPage: true, animations: 'disabled' })
        await page.setViewportSize({ width: 390, height: 844 })
        assert.equal(await page.getByRole('button', { name: '配置中心', exact: true }).count(), 0)
        const hero = await page.locator('.gooci-logo--hero').boundingBox()
        assert.ok(hero.x >= 0 && hero.x + hero.width <= 390, JSON.stringify(hero))
        await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-mobile.png'), fullPage: true, animations: 'disabled' })
        await page.setViewportSize({ width: 1440, height: 1000 })
        await page.getByRole('button', { name: /^(打开侧边栏|Open sidebar)$/ }).click()
        await page.locator('.gooci-logo--sidebar').waitFor()
      }
      if (username === 'admin') {
        await page.getByRole('button', { name: /^(设置|Settings)$/ }).click()
        await page.getByRole('button', { name: /^(模型|Models)$/ }).click()
      }
      return { context, page }
    }
    await mkdir(join(pluginRoot, '.artifacts/ui'), { recursive: true })
    const { context, page } = await login('browser-user')
    await page.getByRole('button', { name: '账号菜单', exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '配置中心', exact: true }).count(), 0)
    assert.equal(await page.getByRole('button', { name: /^(设置|Settings)$/ }).count(), 0)
    await page.keyboard.press('Meta+Alt+Comma')
    await page.keyboard.press('Control+Alt+Comma')
    assert.equal(await page.getByRole('dialog').count(), 0)
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/model-user-light.png'), fullPage: true, animations: 'disabled' })
    await page.emulateMedia({ colorScheme: 'dark' })
    await page.screenshot({ path: join(pluginRoot, '.artifacts/ui/model-user-dark.png'), fullPage: true, animations: 'disabled' })
    await context.close()
    const { page: administrator } = await login('admin')
    const adminDialog = administrator.getByRole('dialog')
    await adminDialog.getByRole('button', { name: '添加模型提供商' }).waitFor()
    await adminDialog.getByRole('button', { name: /编辑.*DeepSeek|Edit.*DeepSeek/ }).click()
    await adminDialog.getByLabel('API 密钥', { exact: true }).waitFor()
    assert.match(await adminDialog.innerText(), /API 密钥|API Key/)
    assert.equal(await adminDialog.getByLabel('API 密钥', { exact: true }).isEnabled(), true)
    await administrator.screenshot({ path: join(pluginRoot, '.artifacts/ui/model-admin.png'), fullPage: true, animations: 'disabled' })
    await administrator.goto(app.url + '/admin/users')
    await administrator.getByRole('link', { name: 'Gooci AIOS · 返回工作空间' }).waitFor()
    await administrator.locator('.gooci-logo--admin').waitFor()
    await administrator.screenshot({ path: join(pluginRoot, '.artifacts/ui/brand-admin.png'), fullPage: true, animations: 'disabled' })
    assert.equal(errors.length, 0, errors.join('\n'))
  } finally {
    await browser?.close(); await app?.close(); await rm(home, { recursive: true, force: true })
  }
})
