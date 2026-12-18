// 直接运行时传入本地 Playwright 模块路径；凭据仅由运行环境提供。
import assert from 'node:assert/strict'
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || 'playwright')
const root = process.env.WORKBENCH_ORIGIN || 'http://127.0.0.1:20000'
export const business = [['图文档管理', '/archive'], ['质量检验', '/inspection'], ['订单管理', '/orders'], ['报告生成器', '/report']]
export const ai = [['智谷 AI', '20010'], ['GOOCI AI 中台', '20004']]
export const text = (page, label) => page.getByText(label, {exact: true}).first()
export async function login(context, ops = false) {
  const p = await context.newPage()
  const prefix = ops ? 'OPS' : 'TENANT'
  await p.goto(root + (ops ? '/opslogin' : '/workbench/home'))
  await p.locator('input[type=text]:visible').first().fill(process.env[`${prefix}_LOGIN`])
  const pwd = p.locator('input[type=password]:visible').first()
  await pwd.fill(process.env[`${prefix}_PASSWORD`])
  await pwd.press('Enter')
  await p.waitForURL(ops ? /\/ops\// : /\/workbench\/home/)
  // 隔离联调企业不依赖延伟业务模块。仅等待工作台完成首次加载，具体入口由用例断言。
  if (!ops) await p.waitForLoadState('networkidle')
  return p
}
export async function run(task) {
  const browser = await chromium.launch({channel: process.env.CHROME_CHANNEL || 'chrome'})
  try {
    const context = await browser.newContext({ viewport: {width: 1500, height: 960} })
    context.setDefaultTimeout(12000)
    const failures = []
    context.on('page', p => {
      p.on('pageerror', e => failures.push(['pageerror', e.name, e.message.split(/https?:|\n/)[0].slice(0, 90)]))
      p.on('console', e => { if (e.type() === 'error') failures.push(['console',e.text().split(/https?:|\n/)[0].slice(0,90)]) })
    })
    context.on('response', r => {
      const url = new URL(r.url())
      if (r.status() >= 400) failures.push([url.port, r.status(), url.pathname.replace(/[a-z0-9_-]{24,}/gi, ':id')])
    })
    try { await task(context) } finally { if (failures.length) console.log('浏览器异常',failures.slice(0,12)) }
    assert.equal(failures.length, 0, '浏览器出现错误')
  } catch (e) {
    console.error(e.name, e.message.split(/https?:|\n/)[0].slice(0, 140))
    process.exitCode = 1
  } finally { await browser.close() }
}
// 只供已获授权的隔离成员调用。登录流程与普通员工一致，不读凭据、票据或会话内容。
export async function verifyZhigu(home, expectedMenus, screenshotPath) {
  assert.ok(Array.isArray(expectedMenus) && expectedMenus.length, '请提供该成员按授权应可见的菜单')
  const { frame, back } = await openTool(home, ...ai[0])
  const checkText = async label => frame.getByText(label, { exact: true }).first().waitFor({state:'visible'})
  await frame.locator('html[data-zhigu-shell] .zhigu-wordmark:visible').first().waitFor()
  await checkText('懂制造，更懂你的工厂')
  await checkText('默认工作区')
  for (const name of expectedMenus) await checkText(name)
  for (const name of ['智能体','模型']) {
    await frame.getByRole('button', { name: new RegExp(name) }).first().waitFor({state:'visible'})
  }
  await frame.locator('textarea:visible,[contenteditable=true]:visible').first().waitFor()
  assert.equal(await frame.locator('input[type=password]:visible,#tenant-trigger:visible').count(),0)
  assert.equal(await frame.locator('meta[name="gooci-catalog"][content="tenant"]').count(),1)
  const dark = await frame.evaluate(() => {
    const root = document.documentElement
    for (const el of [document.querySelector('main'), document.body, root]) {
      if (!el) continue
      const color = getComputedStyle(el).backgroundColor
      const rgb = /^rgb\((\d+), (\d+), (\d+)\)$/.exec(color)
      if (rgb) return 0.2126*rgb[1]+0.7152*rgb[2]+0.0722*rgb[3] < 128
    }
    return false
  })
  assert.ok(dark, '未确认智谷深色工作界面')
  if (screenshotPath) {
    await frame.locator('body').screenshot({path:screenshotPath,mask:[frame.locator('.gooci-sidebar-account')]})
  }
  await back()
}
export async function openTool(home, name, port) {
  const context = home.context()
  const existing = new Set(context.pages())
  await text(home, name).click()
  for (let i=0; i<100; i++) {
    for (const tab of context.pages()) {
      if (tab !== home && existing.has(tab)) continue
      const frame = tab.frames().find(f => new URL(f.url(), root).port === port)
      if (frame) {
        await frame.locator('body').waitFor()
        return { tab, frame, async back() {
          if (tab !== home) await tab.close()
          if (new URL(home.url()).pathname !== '/workbench/home') await home.goto(root + '/workbench/home')
          await text(home, name).waitFor()
        } }
      }
    }
    await new Promise(resolve => setTimeout(resolve, 150))
  }
  throw new Error(`${name} 未到达 ${port}`)
}
