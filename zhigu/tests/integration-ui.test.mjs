import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { join } from 'node:path'
import { mkdir } from 'node:fs/promises'
import { setup } from './integration-fixtures.mjs'
import { fixture, rpc, success, eventually } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'

test('browser: cross-site iframe boots native DSH without cookies and exchanges messages through the native UI', { timeout: 90000 }, async () => {
  let f, browser, tickets = 0
  const model = await fixture()
  const parent = createServer(async (req, res) => {
    if (req.url === '/ticket') {
      tickets++
      let raw = ''; for await (const part of req) raw += part
      const data = JSON.parse(raw)
      const response = await f.ticket(undefined, { embed_nonce: data.embed_nonce, code_challenge: data.code_challenge })
      res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(response.body)); return
    }
    res.setHeader('content-type', 'text/html')
    res.end(`<!doctype html><iframe title="DSH" style="width:100%;height:900px;border:0" src="${f.app.url}/embed/${f.integration.clientId}?parent_origin=${encodeURIComponent(origin)}"></iframe><script>
      window.uiMessages=[];
      window.addEventListener('message',async event=>{
        if(event.origin!==${JSON.stringify(f.app.url)} || event.source!==document.querySelector('iframe').contentWindow)return;
        window.uiMessages.push(event.data);
        if(event.data.type!=='dsh:ready')return;
        const ticket=await fetch('/ticket',{method:'POST',body:JSON.stringify(event.data)}).then(r=>r.json());
        event.source.postMessage({type:'dsh:ticket',ticket:ticket.ticket,embed_nonce:event.data.embed_nonce},event.origin);
      });
      window.uiRequest=(method,params={},requestId=crypto.randomUUID())=>new Promise((resolve,reject)=>{
        const ready=window.uiMessages.findLast(m=>m.type==='dsh:ui:ready');
        if(!ready){reject(Error('UI not ready'));return;}
        const timer=setTimeout(()=>{window.removeEventListener('message',receive);reject(Error('UI timeout'));},5000);
        function receive(event){
          if(event.origin!==${JSON.stringify(f.app.url)} || event.source!==document.querySelector('iframe').contentWindow
            || event.data.type!=='dsh:ui:response' || event.data.channelId!==ready.channelId || event.data.requestId!==requestId)return;
          clearTimeout(timer);window.removeEventListener('message',receive);resolve(event.data);
        }
        window.addEventListener('message',receive);
        document.querySelector('iframe').contentWindow.postMessage({type:'dsh:ui:request',version:1,clientId:ready.clientId,channelId:ready.channelId,requestId,method,params},${JSON.stringify(f.app.url)});
      });</script>`)
  })
  await new Promise(resolve => parent.listen(0, resolve))
  const origin = 'http://localhost:' + parent.address().port
  try {
    f = await setup(origin)
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_EMBED_MODEL' }))
    success(await rpc(f.admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'fixture', name: 'Fixture', maxTokens: 128 }] } }))
    success(await rpc(f.admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'fixture', reasoningEffort: 'off' } }))
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', args: ['--test-third-party-cookie-phaseout'] })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'zh-CN' }), page = await context.newPage(), errors = [], settingsStatuses = []
    await context.addInitScript(() => {
      // Exercise the same missing APIs as an HTTP LAN iframe.
      if (window !== window.parent) {
        Object.defineProperty(crypto, 'subtle', { configurable: true, value: undefined })
        Object.defineProperty(crypto, 'randomUUID', { configurable: true, value: undefined })
      }
      window.accountMounted = false
      new MutationObserver(records => {
        for (const record of records) for (const node of record.addedNodes) {
          if (node.nodeType === 1 && (node.matches('.gooci-sidebar-account') || node.querySelector('.gooci-sidebar-account'))) window.accountMounted = true
        }
      }).observe(document, { childList: true, subtree: true })
    })
    await page.clock.install()
    page.on('pageerror', error => errors.push(error.message))
    page.on('console', message => { if (message.type() === 'error') errors.push(message.text()) })
    page.on('response', response => { if (new URL(response.url()).pathname === '/api/settings/describe') settingsStatuses.push(response.status()) })
    await page.goto(origin)
    const frame = page.frameLocator('iframe')
    try { await frame.locator('.gooci-logo--sidebar').waitFor({ timeout: 25000 }) }
    catch (error) { console.error('Browser diagnostics', errors, await page.frames()[1]?.locator('body').innerText(), f.app.stderr()); throw error }
    assert.equal((await context.cookies(f.app.url)).length, 0, 'Embedded auth creates no browser cookie')
    assert.equal(await frame.getByRole('button', { name: '配置中心', exact: true }).count(), 0)
    const embedded = page.frames().find(row => row.url().includes('/embed/'))
    await page.waitForFunction(() => window.uiMessages.some(m => m.type === 'dsh:ui:ready'))
    const ui = (method, params = {}, requestId) => page.evaluate(args => window.uiRequest(...args), [method, params, requestId])
    assert.equal(await embedded.evaluate(() => window.accountMounted), false, 'Account never flashes before configuration')
    assert.equal(await frame.getByRole('button', { name: '账号菜单', exact: true }).count(), 0)
    assert.equal((await ui('ui.getState')).result.accountVisible, false)
    await mkdir('.artifacts/integration', { recursive: true })
    await page.screenshot({ path: '.artifacts/integration/iframe-default.png', fullPage: true, animations: 'disabled' })
    const channelId = await page.evaluate(() => window.uiMessages.find(m => m.type === 'dsh:ui:ready').channelId)
    await embedded.evaluate(({ origin, channelId, clientId }) => {
      const data = { type: 'dsh:ui:request', version: 1, clientId, channelId, requestId: 'forged', method: 'ui.configure', params: { accountVisible: true } }
      dispatchEvent(new MessageEvent('message', { origin: 'https://evil.example', source: parent, data }))
      dispatchEvent(new MessageEvent('message', { origin, source: window, data }))
    }, { origin, channelId, clientId: f.integration.clientId })
    assert.equal((await ui('ui.getState')).result.accountVisible, false, 'Wrong origins and sources cannot configure UI')
    assert.equal((await ui('ui.configure', { accountVisible: true })).ok, true)
    await frame.getByRole('button', { name: '账号菜单', exact: true }).click()
    await frame.getByRole('menu').waitFor()
    assert.equal((await ui('ui.configure', { accountVisible: false })).ok, true)
    await frame.getByRole('button', { name: '账号菜单', exact: true }).waitFor({ state: 'detached' })
    assert.equal(await frame.getByRole('menu').count(), 0, 'Hiding accounts unmounts their open menu portal')
    assert.equal((await ui('sidebar.toggle', {}, 'toggle-once')).ok, true)
    await frame.locator('[data-sidebar-collapsed]').waitFor()
    assert.equal((await ui('sidebar.toggle', {}, 'toggle-once')).ok, true)
    assert.equal(await frame.locator('[data-sidebar-collapsed]').count(), 1, 'Duplicate toggle is applied once')
    await ui('sidebar.toggle')
    await frame.locator('[data-sidebar-collapsed]').waitFor({ state: 'detached' })
    await page.clock.runFor(1000)
    assert.equal((await ui('conversation.show')).ok, true)
    const result = await embedded.evaluate(async () => ({ me: await fetch('/auth/me').then(r => r.json()), solutions: await fetch('/gooci/rbac/solutions').then(r => r.json()) }))
    await frame.locator('[contenteditable=true]').fill('USER_EMBED')
    await frame.getByRole('button', { name: '发送消息', exact: true }).click()
    await frame.getByText('REPLY_USER_EMBED', { exact: true }).waitFor({ timeout: 25000 })
    assert.equal(await frame.getByRole('dialog', { name: '预览版说明', exact: true }).count(), 0)
    assert.equal(result.me.user.role, 'user'); assert.equal(result.solutions.items[0].id, f.solution.id)
    assert.ok(!errors.some(error => /Failed to load plugins|SecurityError/.test(error)), errors.join('\n'))
    assert.ok(settingsStatuses.length > 0, 'Native UI initializes its settings mirror')
    assert.ok(settingsStatuses.every(status => status === 200), 'Settings initialization must not return HTTP errors: ' + settingsStatuses.join(', '))
    await page.clock.runFor(1000)
    await frame.locator('.gooci-logo--sidebar').waitFor()
    await mkdir('.artifacts/integration', { recursive: true }); await page.screenshot({ path: '.artifacts/integration/iframe.png', fullPage: true, animations: 'disabled' })
    await page.clock.fastForward(541000)
    await eventually(() => tickets >= 2)
    await eventually(async () => (await f.admin.request('/gooci/rbac/audit?tenantId=' + f.tenantId)).body.filter(item => item.action === 'integration.login').length >= 2)
    assert.equal((await ui('ui.getState')).channelId, channelId, 'Auth renewal preserves the UI channel')
    assert.equal((await ui('ui.getState')).result.accountVisible, false)
    await page.reload(); await page.frameLocator('iframe').locator('.gooci-logo--sidebar').waitFor({ timeout: 25000 })
    await page.waitForFunction(() => window.uiMessages.some(m => m.type === 'dsh:ui:ready'))
    assert.notEqual((await ui('ui.getState')).channelId, channelId, 'Reload creates a fresh UI channel')
    assert.equal((await ui('ui.getState')).result.accountVisible, false)
    assert.equal(await page.frameLocator('iframe').getByRole('dialog', { name: '预览版说明', exact: true }).count(), 0)
    assert.equal((await f.admin.request('/gooci/rbac/tenant?tenantId=' + f.tenantId)).body.members.length, 1)
    await page.evaluate(origin => document.querySelector('iframe').contentWindow.postMessage({ type: 'dsh:logout' }, origin), f.app.url)
    await page.frameLocator('iframe').getByRole('alert').filter({ hasText: '已退出 AI 助手' }).waitFor()
    await page.waitForFunction(() => window.uiMessages.some(m => m.type === 'dsh:error' && m.message.includes('已退出 AI 助手')))
  } finally { await browser?.close(); await f?.close(); await model.close(); await new Promise(resolve => { parent.close(resolve); parent.closeAllConnections() }) }
})

test('browser: platform admin manages integration credentials, origins and default roles', { timeout: 90000 }, async () => {
  const f = await setup(); let browser
  try {
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_INTEGRATION_ADMIN' }))
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1080 }, locale: 'zh-CN' })
    const split = f.admin.cookie.indexOf('=')
    await context.addCookies([{ name: f.admin.cookie.slice(0, split), value: f.admin.cookie.slice(split + 1), url: f.app.url }])
    const page = await context.newPage(); await page.goto(f.app.url)
    await page.getByRole('button', { name: '账号菜单', exact: true }).waitFor()
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    await page.getByRole('tab', { name: '租户管理', exact: true }).click()
    await page.getByRole('button', { name: '管理 ai-demo', exact: true }).click()
    await page.getByRole('tab', { name: '第三方接入', exact: true }).click()
    await page.getByRole('button', { name: '新增接入应用', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '新增接入应用', exact: true })
    await dialog.getByLabel('应用名称', { exact: true }).fill('演示业务系统')
    await dialog.getByLabel('Client ID', { exact: true }).fill('demo-system')
    await dialog.getByLabel('身份源标识', { exact: true }).fill('demo-system')
    await dialog.getByLabel('第三方租户标识', { exact: true }).fill('demo-tenant')
    await dialog.getByLabel('允许嵌入来源（每行一个）', { exact: true }).fill('http://127.0.0.1:5555')
    assert.equal(await dialog.getByRole('checkbox', { name: '租户管理员', exact: true }).count(), 0)
    await dialog.getByRole('checkbox', { name: '对话助手 · v1', exact: true }).check()
    await dialog.getByRole('button', { name: '保存接入', exact: true }).click()
    await page.getByRole('dialog', { name: '接入密钥', exact: true }).waitFor()
    await page.getByRole('button', { name: '关闭密钥', exact: true }).click()
    const card = page.getByRole('row', { name: '演示业务系统', exact: true })
    await card.getByRole('button', { name: '停用接入', exact: true }).click()
    await card.getByRole('button', { name: '启用接入', exact: true }).waitFor()
    await card.getByRole('button', { name: '查看密钥', exact: true }).click()
    await page.getByRole('dialog', { name: '接入密钥', exact: true }).waitFor()
    await page.getByRole('button', { name: '关闭密钥', exact: true }).click()
    const saved = (await f.admin.request('/gooci/integrations?tenantId=' + f.tenantId)).body.items.find(item => item.name === '演示业务系统')
    assert.equal(saved.disabled, true); assert.deepEqual(saved.defaultRoles, [f.tenantId + ':member'])
    await mkdir('.artifacts/integration', { recursive: true }); await page.screenshot({ path: '.artifacts/integration/admin.png', fullPage: true })
  } finally { await browser?.close(); await f.close() }
})
