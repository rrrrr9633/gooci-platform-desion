// Local-only synthetic launch service. All model traffic goes to the test Spring server.
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, readFile, readdir, realpath, rm } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pipeline } from 'node:stream/promises'
import { setTimeout as delay } from 'node:timers/promises'

const origin = 'http://127.0.0.1:20009'
const image = 'node:22-bookworm-slim@sha256:bb1bfa8eeb0ecbb463fc52f1b689d147b73f53cc57ab6cf0d22eb27504e27070'
const docker = (...args) => execFileSync('docker', args, { encoding: 'utf8' }).trim()

async function checkSettings(dir, safe) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const file = join(dir, entry.name)
    if (entry.isDirectory()) await checkSettings(file, safe)
    if (entry.isFile() && /^(?:settings\.yaml|\.credentials\.yaml|\.env)$/.test(entry.name)) {
      assert.ok(safe(await readFile(file, 'utf8')), 'test secret in employee configuration')
    }
  }
}

export async function employees(browser, spring, enterpriseId, tenant, safe, test) {
  const { deploymentId, credential, users } = tenant
  const codes = new Map(), checks = [], issues = [], contexts = [], calls = []
  const gateway = createServer(async (req, res) => {
    try {
      const deny = () => { res.writeHead(403); res.end() }
      const send = data => { res.setHeader('Content-Type', 'application/json'); res.end(JSON.stringify({ code: 0, data })) }
      if (req.method !== 'POST' || req.headers['x-gooci-deployment-credential'] !== credential) return deny()
      const chunks = []
      for await (const c of req) chunks.push(c)
      const raw = Buffer.concat(chunks)
      const { deploymentId: id, code, userId, action, enterpriseId: company, provider, body } = JSON.parse(raw)
      if (id !== deploymentId) return deny()
      const modules = ['AI_HUB']
      if (req.url === '/api/cloud-launch/redeem') {
        const userId = codes.get(code)
        if (!userId) return deny()
        codes.delete(code)
        return send({ userId, appCode: 'AI_HUB', modules })
      }
      if (!users.includes(userId)) return deny()
      const access = req.url === '/api/cloud-launch/access' && !action
        || req.url === '/api/cloud-launch/access?scope=plant-projects' && ['list', 'create'].includes(action)
      if (!access && (company !== enterpriseId || !/^\/api\/cloud-launch\/(models|model-chat)$/.test(req.url))) return deny()
      const upstream = await fetch(spring + req.url, { method: 'POST', body: raw, redirect: 'error',
        headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential } })
      if (body?.messages) calls.push({ userId, route: `${provider}/${body.model}`, ok: upstream.ok,
        stream: !!body.stream, tools: body.tools?.length ?? 0, status: upstream.status,
        lastUser: JSON.stringify(body.messages?.filter(m => m.role === 'user').map(m => m.content) ?? []),
        roles: body.messages?.map(m => [m.role, JSON.stringify(m).includes('[GOOCI 当前自研项目]'), JSON.stringify(m).includes('.gooci-plants/')]),
        system: JSON.stringify(body.messages?.filter(m => m.role === 'system' || m.role === 'developer') ?? []) })
      res.writeHead(upstream.status, { 'Content-Type': upstream.headers.get('content-type') ?? 'application/json' })
      if (upstream.body) await pipeline(upstream.body, res)
      else res.end()
    } catch { if (!res.destroyed) { issues.push('proxy error'); res.destroy() } }
  })
  const build = await realpath(process.env.MODEL_UI_BUILD)
  const host = docker('context', 'inspect', '--format', '{{.Endpoints.docker.Host}}')
  assert.ok(host.startsWith('unix://'))
  const imageId = docker('image', 'inspect', '--format', '{{.Id}}', image)
  assert.match(imageId, /^sha256:[0-9a-f]{64}$/)
  const tmp = await mkdtemp(join(tmpdir(), 'gooci-model-ui-'))
  const home = join(tmp, 'home'), cwd = join(tmp, 'workspace')
  let child, closing
  const close = () => closing ??= (async () => {
    await Promise.allSettled(contexts.map(c => c.close()))
    if (child?.pid && child.exitCode === null && child.signalCode === null) {
      const done = once(child, 'exit')
      try { process.kill(-child.pid, 'SIGTERM') } catch {}
      await Promise.race([done, delay(2500)])
      if (child.exitCode === null && child.signalCode === null) {
        try { process.kill(-child.pid, 'SIGKILL') } catch {}
        await done
      }
    }
    gateway.close(); gateway.closeAllConnections()
    try { await checkSettings(tmp, safe) } finally { await rm(tmp, { recursive: true, force: true }) }
  })()
  const stop = () => close().finally(() => process.exit(130))
  process.once('SIGTERM', stop); process.once('SIGINT', stop)
  try {
    await mkdir(home); await mkdir(cwd)
    const probe = createServer().listen(20009, '127.0.0.1')
    await once(probe, 'listening'); await new Promise(resolve => probe.close(resolve))
    gateway.listen(0, '127.0.0.1'); await once(gateway, 'listening')
    const env = { PATH: process.env.PATH, HOME: home, DSH_HOME: home, DOCKER_HOST: host,
      LANG: 'zh_CN.UTF-8', GOOCI_EMPLOYEE_IMAGE_ID: imageId, GOOCI_DELIVERY_EDITION: 'local',
      GOOCI_LOCAL_HARNESS_ORIGIN: origin, GOOCI_EMPLOYEE_PUBLIC_ORIGIN: origin,
      GOOCI_LOCAL_DEPLOYMENT_ID: deploymentId, GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL: credential,
      GOOCI_LOCAL_WORKBENCH_ORIGIN: `http://127.0.0.1:${gateway.address().port}` }
    child = spawn(process.execPath, [join(build, 'apps/cli/lib/bin.js'), '--profile', 'web', '--host',
      '127.0.0.1', '--port', '20009', '--no-open'], { cwd, env, detached: true, stdio: 'ignore' })
    for (let n = 0; ; n++) {
      assert.ok(n < 120 && child.exitCode === null, 'isolated host startup')
      if ((await fetch(origin).catch(() => null))?.status === 401) break
      await delay(150)
    }
    const login = async userId => {
      assert.ok(users.includes(userId))
      const code = randomBytes(32).toString('base64url')
      codes.set(code, userId)
      const ctx = await browser.newContext({ locale: 'zh-CN', viewport: { width: 1460, height: 940 }, serviceWorkers: 'block' })
      contexts.push(ctx)
      const page = await ctx.newPage()
      page.setDefaultTimeout(14000)
      page.on('pageerror', e => issues.push(e.name))
      page.on('websocket', socket => {
        for (const event of ['framereceived', 'framesent']) socket.on(event, ({ payload }) => {
          if (!safe(String(payload))) issues.push('unsafe websocket frame')
        })
      })
      // Check the response before letting Chrome navigate away from /gooci/enter.
      // Reading it with response.text() after the redirect can lose the document.
      const cdp = await ctx.newCDPSession(page)
      const seen = new Set()
      cdp.on('Fetch.requestPaused', async event => {
        const { requestId, request, resourceType: type, responseStatusCode: status, responseHeaders = [] } = event
        const url = new URL(request.url)
        const label = `${type}:${status ?? 'request'}`
        try {
          if (url.origin !== origin) {
            await cdp.send('Fetch.failRequest', { requestId, errorReason: 'BlockedByClient' })
            return
          }
          if (!safe(request.url + JSON.stringify(request.headers) + (request.postData ?? ''))) issues.push(`unsafe request ${type}`)
          if (!status) {
            await cdp.send('Fetch.continueRequest', { requestId, interceptResponse: ['Document', 'Fetch', 'XHR'].includes(type) })
            return
          }
          const expectedDenial = status === 403 && request.method === 'POST' && /^\/gooci\/plants(?:\/develop)?$/.test(url.pathname)
          if (status >= 400 && !expectedDenial && !url.pathname.includes('manifest')) issues.push(`HTTP ${status} ${url.pathname.split('/').pop()}`)
          if (!safe(JSON.stringify(responseHeaders))) issues.push(`unsafe headers ${label}`)
          const mime = responseHeaders.find(h => h.name.toLowerCase() === 'content-type')?.value ?? ''
          if (status !== 204 && status !== 304 && !(status >= 300 && status < 400) && request.method !== 'HEAD' && !mime.includes('text/event-stream')) {
            const { body, base64Encoded } = await cdp.send('Fetch.getResponseBody', { requestId })
            const ok = safe(base64Encoded ? Buffer.from(body, 'base64').toString('utf8') : body)
            if (!ok) issues.push(`unsafe body ${label}`)
            checks.push(ok)
            seen.add(type)
          }
          await cdp.send('Fetch.continueRequest', { requestId })
        } catch {
          issues.push(`capture failed ${label}`)
          await cdp.send('Fetch.failRequest', { requestId, errorReason: 'Failed' }).catch(() => {})
        }
      })
      await cdp.send('Fetch.enable', { patterns: [{ urlPattern: '*', requestStage: 'Request' }] })
      await page.goto(`${origin}/gooci/enter?code=${code}`, { waitUntil: 'commit' })
      await page.waitForURL(origin + '/', { timeout: 18000 })
      await page.getByText('新会话', { exact: true }).first().waitFor({ timeout: 25000 })
      assert.ok(seen.has('Document') && (seen.has('Fetch') || seen.has('XHR')), 'incomplete browser capture')
      return employeePage(page, userId, calls)
    }
    await test(login)
    for (const ctx of contexts) {
      const storage = await ctx.pages()[0].evaluate(() => JSON.stringify([localStorage, sessionStorage]))
      assert.ok(safe(storage), 'test secret in employee storage')
    }
    assert.deepEqual(issues, [])
    assert.ok(checks.length > 0 && checks.every(Boolean), 'employee response not verified')
  } finally {
    process.off('SIGTERM', stop); process.off('SIGINT', stop)
    await close()
  }
}

function employeePage(page, userId, calls) {
  const text = label => page.getByText(label, { exact: true }).first()
  const trigger = page.locator('button[aria-label^="选择模型"]:visible').first()
  const options = page.getByRole('menuitemradio')
  const noKey = async () => {
    assert.doesNotMatch(await page.locator('body').innerText(),
      /API\s*密钥|添加提供方|添加自定义提供方|打开配置文件|配置密钥|填写\s*SK|API\s*Key/i)
  }
  const model = route => route.startsWith('custom/') ? route.split('/')[1] : /deepseek.*flash/i
  const box = page.locator('[contenteditable=true]:visible').last()
  const submit = async message => {
    await box.click()
    if ((await box.innerText()).trim()) await box.fill('')
    await page.keyboard.insertText(message)
    assert.ok((await box.innerText()).includes(message), 'composer did not accept the test message')
    await box.press('Enter')
  }
  const plants = async () => page.evaluate(async () => {
    const result = await fetch('/gooci/plants', { cache: 'no-store' })
    return (await result.json()).plants.map(p => p.appCode).sort()
  })
  const post = (path, data) => page.evaluate(async ([url, body]) => (await fetch(url, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  })).status, [path, data])
  const receipt = () => page.waitForResponse(r => r.request().method() === 'POST' && r.url() === origin + '/gooci/plants/develop')
  return {
    async tools(allowed) {
      const access = page.waitForResponse(r => r.url() === origin + '/gooci/session')
      await page.evaluate(() => window.dispatchEvent(new Event('focus')))
      const state = await (await access).json()
      assert.equal(state.modules.includes('PLANT_MANAGEMENT'), allowed, 'employee capability')
      await text('自研系统管理').waitFor({ state: allowed ? 'visible' : 'hidden' })
      if (allowed) {
        await text('自研系统管理').click(); await text('创建项目').waitFor()
        await text('AI中台').click(); await text('提出定制需求').waitFor()
      } else {
        for (const label of ['提出定制需求', '创建项目']) assert.equal(await text(label).isVisible(), false)
        assert.deepEqual(await plants(), [])
        assert.equal(await post('/gooci/plants', { shortName: 'BLOCKED' }), 403, 'manual create must be denied')
      }
    },
    async denied(prompt) {
      const count = calls.length, response = receipt()
      await submit(prompt)
      assert.equal((await response).status(), 403, 'direct development must be denied')
      await page.getByText(/当前权限不足/).first().waitFor()
      assert.deepEqual(await plants(), [])
      assert.equal(calls.slice(count).filter(c => c.userId === userId).length, 0)
      await box.click(); await page.keyboard.press('ControlOrMeta+a'); await page.keyboard.press('Backspace')
    },
    async develop(prompt, expected, created = true) {
      const start = calls.length, marker = randomBytes(6).toString('hex')
      const message = `${prompt}，包含生产看板 ui-check-${marker}`
      const response = receipt()
      await submit(message)
      const res = await response
      assert.equal(res.status(), 200, 'project admission')
      const project = await res.json()
      assert.match(project.appCode, expected)
      assert.equal(project.created, created)
      assert.ok(project.workspacePath.endsWith('/.gooci-plants/' + project.id))
      assert.ok((await plants()).includes(project.appCode))
      const received = await page.getByText(new RegExp('^PROJECT-' + marker + '-')).last().waitFor({ timeout: 25000 }).then(() => true, () => false)
      const turns = calls.slice(start).filter(c => c.userId === userId && c.lastUser.includes(marker) && c.ok)
      assert.ok(turns.some(c => c.lastUser.includes(message)), 'original development request not delivered')
      const binding = '[GOOCI 当前自研项目] '
      const chat = turns.filter(c => c.system.includes(binding))
      assert.ok(chat.length > 0, 'missing project context: ' + JSON.stringify(calls.slice(start).map(c => [c.stream, c.status, c.tools, c.system.length, c.roles])))
      assert.ok(received, 'project reply did not reach employee chat')
      assert.ok(chat.every(c => c.lastUser.includes(message) && c.system.split(binding).length === 2
        && c.system.includes(binding + project.id)), 'incorrect project binding')
      return project.id
    },
    async personal() {
      await text('新会话').click()
      const selected = page.locator('[aria-current="location"]').filter({ hasText: '个人工作区' })
      if (!await selected.isVisible() && !await page.getByRole('button', { name: '进入工作区' }).count()) {
        await page.getByRole('button', { name: '选择工作区', exact: true }).click()
      }
      await selected.waitFor()
      // The picker closes before connectWorkspace has finished opening the new session.
      const created = page.waitForResponse(r => /\/session\/create$/.test(new URL(r.url()).pathname))
      await text('进入工作区').click()
      const result = (await (await created).json()).result
      assert.ok(result?.ok, 'personal session creation after revocation')
      await text('进入工作区').waitFor({ state: 'hidden' })
      await page.locator('[data-conversation-header-corner]:visible').waitFor({ state: 'hidden' })
      await trigger.waitFor()
      await box.waitFor()
    },
    async enter(preferred) {
      await noKey()
      await text('设置').click()
      for (const label of ['通用设置', '插件', 'Agent 预设', '已归档会话']) await text(label).waitFor()
      assert.equal(await page.getByText('模型', { exact: true }).count(), 0)
      await noKey()
      await page.keyboard.press('Escape')
      await text('通用设置').waitFor({ state: 'hidden' })
      await text('选择工作区').click()
      await page.getByText(/个人工作区/).last().waitFor()
      await page.getByText(/已选中/).last().waitFor()
      await text('进入工作区').click()
      await text('进入工作区').waitFor({ state: 'hidden' })
      await trigger.filter({ hasText: model(preferred) }).waitFor()
      await noKey()
    },
    async select(expected, choice, revoked = false) {
      if (revoked) await page.locator('button[aria-label="选择模型"]:visible').waitFor({ timeout: 45000 })
      await trigger.click()
      const pane = page.locator('[role=menu] button[role=menuitem]').first()
      if (await pane.count()) await pane.click()
      if (!expected.length) await text('当前企业暂无可用模型，请联系管理员').waitFor()
      for (const route of expected) await options.filter({ hasText: model(route) }).waitFor()
      assert.equal(await options.count(), expected.length, 'unexpected number of employee models')
      await noKey()
      if (choice) {
        await options.filter({ hasText: model(choice) }).click()
        await trigger.filter({ hasText: model(choice) }).waitFor()
      } else await page.keyboard.press('Escape')
    },
    async send(route, question = '') {
      const marker = randomBytes(6).toString('hex')
      const start = calls.length
      const before = question ? await plants() : null
      await submit(question + 'ui-check-' + marker)
      await page.getByText(`REPLY-${marker}-${route}`, { exact: true }).last().waitFor({ timeout: 20000 })
      if (question) assert.deepEqual(await plants(), before, 'consultation created a project')
      const relevant = calls.slice(start).filter(c => c.userId === userId)
      assert.ok(relevant.some(c => c.ok && c.route === route), 'missing authorized streaming request')
      assert.ok(relevant.filter(c => c.lastUser.includes(marker)).every(c => !c.system.includes('[GOOCI 当前自研项目]')), 'project binding in personal chat')
      await noKey()
      return marker
    },
    async excludes(marker) {
      assert.ok(!(await page.locator('body').innerText()).includes(marker), 'other employee message visible')
    },
  }
}
