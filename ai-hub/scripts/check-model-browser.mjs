// Run with gooci/backend/check-managed-models.sh --browser, not against a running deployment.
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { employees } from './model-browser-employees.mjs'

let source = ''
for await (const chunk of process.stdin) source += chunk
const input = JSON.parse(source)
assert.ok(Number.isInteger(input.port) && input.port > 0 && input.port < 65536)
const spring = `http://127.0.0.1:${input.port}`
const secrets = [input.ops, input.custom, input.official, input.a.credential, input.b.credential]
const safe = text => secrets.every(secret => !text.includes(secret))
const { chromium } = createRequire(join(process.env.MODEL_UI_TOOLS, 'package.json'))('playwright-core')
const gpt = 'custom/gpt-6.3-astra', grok = 'custom/grok-4.7', ds = 'deepseek-official/deepseek-v4-flash'

async function ops(browser) {
  const root = fileURLToPath(new URL('../../gooci/frontend/', import.meta.url))
  const require = createRequire(root + 'package.json')
  const { build } = await import(require.resolve('vite'))
  const vue = (await import(require.resolve('@vitejs/plugin-vue'))).default
  const id = root + 'model-check.js'
  const { output } = await build({ root, configFile: false, envFile: false, publicDir: false, logLevel: 'error',
    plugins: [vue(), { name: 'ops-check', resolveId(x) { if (x === id) return id }, load(x) {
      if (x === id) return `
        import { createApp, h, ref } from 'vue'
        import ElementPlus from 'element-plus'
        import 'element-plus/dist/index.css'
        import Models from './src/views/ops/OpsAiModels.vue'
        const company = ref('a'); window.switchTo = id => company.value = id
        createApp({render: () => h(Models, {key: company.value, enterprise: company.value, name: company.value})})
          .use(ElementPlus).mount('#app')`
    } }], build: { write: false, minify: false, rollupOptions: { input: id, output: { inlineDynamicImports: true } } } })
  const p = await browser.newPage({ locale: 'zh-CN', viewport: { width: 1350, height: 950 }, serviceWorkers: 'block' })
  const errors = [], site = 'http://ops.test'
  let enterprise = 'a'
  p.on('pageerror', e => errors.push(e.name))
  p.setDefaultTimeout(10000)
  await p.route('**/*', async r => {
    const req = r.request(), { origin, pathname } = new URL(req.url())
    if (origin !== site) return r.abort()
    if (pathname === '/') return r.fulfill({ contentType: 'text/html', body: '<!doctype html><meta charset=utf-8><link rel=stylesheet href="/ops.css"><div id=app></div><script type=module src="/ops.js"></script>' })
    if (pathname === '/ops.js') return r.fulfill({ contentType: 'text/javascript', body: output.find(x => x.isEntry).code })
    if (pathname === '/ops.css') return r.fulfill({ contentType: 'text/css', body: output.filter(x => x.fileName.endsWith('.css')).map(x => x.source).join('\n') })
    const match = /^\/api\/ops\/enters\/([ab])\/ai\/(options|developers|models|providers(\/(custom|deepseek-official))?)$/.exec(pathname)
    if (match?.[1] !== enterprise) return r.abort()
    try {
      const response = await fetch(spring + pathname, { method: req.method(), redirect: 'error', body: req.postData() ?? undefined,
        headers: { 'Content-Type': 'application/json', 'X-Test-Ops': input.ops } })
      const text = await response.text()
      assert.ok(response.ok && safe(text) && JSON.parse(text).code === 0)
      await r.fulfill({ contentType: 'application/json', body: text })
    } catch { errors.push('OPS interface'); await r.abort() }
  })
  await p.goto(site)
  const click = (s, scope = p) => scope.getByText(s, { exact: true }).click()
  const confirm = () => click('确认', p.locator('.el-message-box__btns'))
  const hidden = () => p.locator('.el-dialog').waitFor({ state: 'hidden' })
  const close = async () => { await click('关闭', p.locator('.el-dialog__footer')); await hidden() }
  return {
    async switchTo(id) {
      enterprise = id
      await p.evaluate(value => window.switchTo(value), id)
    },
    async developer(id, enabled) {
      await click('自研系统权限')
      const row = p.locator('.el-table__row').filter({ has: p.getByText(id, { exact: true }) })
      await row.waitFor()
      const toggle = row.locator('.el-switch')
      assert.equal(await toggle.evaluate(t => t.classList.contains('is-checked')), !enabled)
      const response = p.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/ai/developers'))
      await toggle.click(); await confirm()
      const result = await (await response).json()
      assert.equal(result.data.includes(id), enabled)
      await close()
      assert.deepEqual(errors, [])
    },
    async grant(revoke = false) {
      await click('企业模型授权')
      if (!revoke) { await click('deepseek-v4-flash'); await click('gpt-6.3-astra') }
      await click('grok-4.7')
      if (!revoke) { await p.locator('.el-select').click(); await click(gpt, p.locator('.el-select-dropdown:visible')) }
      await click('保存企业授权')
      if (revoke) await confirm()
      await hidden()
    },
    async provider(custom, op, key) {
      await click('企业模型密钥')
      const section = p.locator('.models section').filter({ hasText: custom ? '自定义' : 'DeepSeek 官方' })
      const box = section.locator('input[type=password]')
      assert.ok(!(await box.inputValue()))
      if (key) {
        assert.ok((await section.innerText()).includes('无可用密钥'))
        await box.fill(key)
      }
      const result = p.waitForResponse(r => r.request().method() === 'POST' && r.url().includes('/ai/providers/'))
      await click(op, section)
      await p.getByText(`仅影响「${enterprise}」`, { exact: false }).waitFor()
      await confirm(); await result
      await close()
      assert.ok(safe(await p.evaluate(() => JSON.stringify([localStorage, sessionStorage]))))
      assert.deepEqual(errors, [])
    },
  }
}

const browser = await chromium.launch({ channel: 'chrome' })
try {
  const admin = await ops(browser)
  await admin.grant()
  await admin.provider(true, '保存密钥并启用', input.custom)
  await employees(browser, spring, 'a', input.a, safe, async login => {
    const [alice, amy] = await Promise.all(input.a.users.map(login))
    await Promise.all([alice.enter(gpt), amy.enter(gpt)])
    await alice.select([gpt, grok], grok)
    await amy.select([gpt, grok])
    const [first, second] = await Promise.all([alice.send(grok), amy.send(gpt)])
    await alice.excludes(second); await amy.excludes(first)
    console.log('PASS linked OPS default, missing key hidden, independent concurrent model choices and streams')
    await alice.tools(false)
    await alice.denied('我要开发一个 XX 系统')
    await alice.send(grok)
    await admin.developer('alice', true)
    await alice.tools(true); await amy.tools(false)
    await amy.denied('搭建轻量级 MES 平台')
    await alice.send(grok, '怎么搭建 MES 平台？')
    console.log('PASS developer off by default, manual/chat denial, ordinary chat, OPS grant and consultation')
    const mes = await alice.develop('搭建轻量级 MES 平台', /^EXT_MES$/)
    assert.equal(await alice.develop('搭建轻量级 MES 平台', /^EXT_MES$/, false), mes)
    await alice.develop('我要开发一个仓库管理系统', /^EXT_APP_[0-9A-F]{16}$/)
    await admin.developer('alice', false)
    await alice.denied('继续完善看板')
    await alice.tools(false)
    await alice.personal()
    await alice.send(gpt)
    console.log('PASS original prompt in project session, stable retry, generated name, revoke existing session, personal chat')
    // The new personal session uses the default; revoke a model actually in use here.
    await alice.select([gpt, grok], grok)
    await alice.send(grok)
    await admin.provider(false, '保存密钥并启用', input.official)
    await admin.grant(true)
    await alice.select([gpt, ds], gpt, true)
    await alice.send(gpt)
    await admin.provider(true, '停用并保留密钥')
    await amy.select([ds], ds, true)
    await amy.send(ds)
    console.log('PASS single grant revoked, same chat resumed, custom disabled, official stream')
  })
  await admin.provider(true, '重新启用')
  await admin.switchTo('b')
  await admin.provider(true, '保存密钥并启用', input.custom)
  await employees(browser, spring, 'b', input.b, safe, async login => {
    const bob = await login('bob')
    await bob.enter(gpt); await bob.select([gpt]); await bob.send(gpt)
    await admin.provider(true, '清除密钥')
    await bob.select([], null, true)
    console.log('PASS tenant B grant, independent key cleared, no provider fallback or key entry')
  })
} finally { await browser.close() }
