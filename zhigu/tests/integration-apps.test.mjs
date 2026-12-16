import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { mkdir } from 'node:fs/promises'
import { join } from 'node:path'
import { setup, command } from './integration-fixtures.mjs'
import { client } from './helpers.mjs'
import { rpc, success, eventually } from './native-fixtures.mjs'
import { dataMcp, plannedModel, modelResults } from './analytics-fixtures.mjs'
import { CAPABILITIES, TOOL_NAMES } from '../libs/gooci-dsh-analytics-core/index.mjs'
import { harnessRoot } from '../scripts/profile.mjs'

test('iframe applications: solution allowlist, role capabilities, live grants and native analysis', { timeout: 120000 }, async () => {
  let f, browser, page, analysisCalls = 0
  const errors = [], remote = await dataMcp()
  const model = await plannedModel(body => {
    if (!Array.isArray(body.tools) || !JSON.stringify(body.messages).includes('USER_EMBED_ANALYSIS')) return
    if (analysisCalls++ === 0) return { name: 'data_source_list', input: {} }
  })
  const parent = createServer(async (req, res) => {
    if (req.url === '/ticket') {
      let raw = ''; for await (const part of req) raw += part
      const data = JSON.parse(raw)
      const ticket = await f.ticket({ subject: 'apps-user', login_name: 'dw', display_name: '嵌入用户' }, { embed_nonce: data.embed_nonce, code_challenge: data.code_challenge })
      res.writeHead(ticket.status, { 'content-type': 'application/json' }).end(JSON.stringify(ticket.body)); return
    }
    res.writeHead(200, { 'content-type': 'text/html' }).end(`<!doctype html><iframe title="DSH" style="width:100%;height:900px;border:0" src="${f.app.url}/embed/${f.integration.clientId}?parent_origin=${encodeURIComponent(origin)}"></iframe><script>
      addEventListener('message',async event=>{
        if(event.origin!==${JSON.stringify(f.app.url)} || event.source!==document.querySelector('iframe').contentWindow || event.data.type!=='dsh:ready')return;
        const ticket=await fetch('/ticket',{method:'POST',body:JSON.stringify(event.data)}).then(r=>r.json());
        event.source.postMessage({type:'dsh:ticket',ticket:ticket.ticket,embed_nonce:event.data.embed_nonce},event.origin);
      });</script>`)
  })
  await new Promise(resolve => parent.listen(0, resolve))
  const origin = 'http://localhost:' + parent.address().port
  const ok = async (actor, path, method = 'GET', body) => {
    const result = await actor.request(path, method, body)
    assert.equal(result.status, 200, path + ': ' + result.text); return result.body
  }
  try {
    f = await setup(origin)
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_EMBED_APPS' }))
    success(await rpc(f.admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'analytics', name: 'Analytics fixture', maxTokens: 4096 }] } }))
    success(await rpc(f.admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'analytics', reasoningEffort: 'off' } }))
    await command(f.admin, 'tenant.grants', { tenantId: f.tenantId, resources: ['preset:standard', 'tool:ask_user_question', ...TOOL_NAMES.map(name => 'tool:' + name)] })
    await command(f.admin, 'member.create', { tenantId: f.tenantId, username: 'manager', password: 'apps-test-password', roles: [f.tenantId + ':admin'] })
    const manager = client(f.app)
    await ok(manager, '/auth/login', 'POST', { tenantId: f.tenantId, username: 'manager', password: 'apps-test-password' })
    const mcp = await command(manager, 'mcp.save', { name: '库存 MCP', serverName: 'embedded-apps', url: remote.url, transport: 'streamable-http' })
    const source = await ok(manager, '/gooci/analytics/sources', 'POST', { name: '库存来源', config: { kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } } } })
    const solution = await ok(manager, '/gooci/analytics/solutions', 'POST', { sourceId: source.id, name: '库存分析' })
    const grant = actions => ok(manager, '/gooci/analytics/roles', 'POST', { roleId: f.tenantId + ':member', solutionVersionId: solution.id, actions })
    const viewing = ['artifact:view', 'dataset:execute-bound']
    await grant(viewing)
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', args: ['--test-third-party-cookie-phaseout'] })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'zh-CN' })
    page = await context.newPage(); page.on('pageerror', error => errors.push(error.message))
    const frame = page.frameLocator('iframe')
    const open = async () => {
      await page.goto(origin)
      await frame.locator('.gooci-logo--sidebar').waitFor({ timeout: 25000 })
      return page.frames().find(row => row.url().includes('/embed/'))
    }
    let embedded = await open()
    assert.deepEqual(await embedded.evaluate(async () => (await fetch('/gooci/apps').then(r => r.json())).items), [], 'role access alone cannot bypass the integration solution allowlist')
    assert.equal(await frame.getByRole('button', { name: '应用', exact: true }).count(), 0)
    await ok(f.admin, '/gooci/integrations', 'POST', { ...f.payload, solutions: [f.solution.id, solution.id] })
    // Integration configuration changes invalidate old tokens; re-enter through a fresh handshake.
    embedded = await open()
    await frame.getByRole('button', { name: '应用', exact: true }).click()
    await frame.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await frame.getByRole('tab', { name: '产物中心', exact: true }).waitFor()
    assert.equal(await frame.getByRole('tab').count(), 1)
    assert.equal(await frame.getByRole('button', { name: '配置中心', exact: true }).count(), 0)
    const denied = await embedded.evaluate(async () => Promise.all(['/gooci/apps/dashboard/pages/analysis', '/gooci/analytics/sources?manage=true'].map(async path => (await fetch(path)).status)))
    assert.deepEqual(denied, [403, 403])
    assert.equal((await context.cookies(f.app.url)).length, 0, 'application navigation requires no third-party cookies')
    await mkdir('.artifacts/apps', { recursive: true })
    await page.screenshot({ path: '.artifacts/apps/iframe-viewer.png', fullPage: true })

    await grant([])
    await frame.getByRole('button', { name: '应用', exact: true }).waitFor({ state: 'detached', timeout: 15000 })
    assert.equal(await frame.locator('.gd-panel').count(), 0, 'revocation unmounts the active application')
    await grant(CAPABILITIES)
    await frame.getByRole('button', { name: '应用', exact: true }).click({ timeout: 15000 })
    await frame.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await frame.getByRole('tab', { name: 'AI 分析生成', exact: true }).waitFor()
    assert.equal(await frame.getByRole('tab', { name: '数据源中心', exact: true }).count(), 0)
    await page.screenshot({ path: '.artifacts/apps/iframe-author.png', fullPage: true })
    await frame.getByRole('textbox', { name: '描述你的分析目标', exact: true }).fill('USER_EMBED_ANALYSIS 请列出可用数据源。')
    await frame.getByRole('button', { name: '开始 AI 分析', exact: true }).click()
    await frame.locator('p').filter({ hasText: /^已完成数据分析，请到产物中心预览。$/ }).waitFor({ timeout: 25000 })
    const calls = model.calls.filter(body => Array.isArray(body.tools) && JSON.stringify(body.messages).includes('USER_EMBED_ANALYSIS'))
    assert.ok(calls.length >= 2)
    assert.ok(calls.every(body => body.tools.some(tool => tool.name === 'data_source_list')), 'authorized embedded analysis exposes the controlled dashboard tools')
    assert.ok(calls.every(body => !body.tools.some(tool => /^(bash|read|write|run_code|mcp__)/.test(tool.name))), 'embedded analysis cannot expose local tools or raw MCP tools')
    await eventually(() => modelResults(calls.at(-1)).some(result => JSON.stringify(result).includes(source.currentVersionId)))
    assert.deepEqual(errors, [])
  } catch (error) {
    await mkdir('.artifacts/apps', { recursive: true })
    await page?.screenshot({ path: '.artifacts/apps/iframe-failure.png', fullPage: true }).catch(() => {})
    error.message += '\nBrowser errors: ' + JSON.stringify(errors); throw error
  } finally {
    await browser?.close(); await f?.close(); await remote.close(); await model.close()
    await new Promise(resolve => { parent.close(resolve); parent.closeAllConnections() })
  }
})
