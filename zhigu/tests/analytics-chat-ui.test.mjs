import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createRequire } from 'node:module'
import { mkdir } from 'node:fs/promises'
import { join } from 'node:path'
import { setup, command } from './integration-fixtures.mjs'
import { rpc, success, eventually } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'
import { dataMcp, dashboardSpec, plannedModel, modelResults } from './analytics-fixtures.mjs'

test('embedded chat: choose scheme → generate → preview → edit in same session → search → replay', { timeout: 120000 }, async () => {
  let f, browser, page, generated, sourceVersionId, mode = 'create', step = 0
  const remote = await dataMcp(), errors = [], prompts = [], requests = []
  const model = await plannedModel(body => {
    if (!body.tools?.some(t => t.name === 'data_source_list') || !JSON.stringify(body.messages).includes('CHAT_CREATE')) return
    const last = modelResults(body).at(-1)
    const plans = {
      create: [
        () => ({ name: 'data_source_list', input: {} }),
        () => { sourceVersionId = last[0].sourceVersionId; return { name: 'data_entity_describe', input: { sourceVersionId, entity: 'inventory' } } },
        () => ({ name: 'dataset_save_version', input: { name: '库存记录数', sourceVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT COUNT(*) AS qty FROM inventory' }, semantics: { description: '库存表记录数', confirmed: true } } }),
        () => ({ name: 'artifact_create_draft', input: { spec: { ...dashboardSpec(last.id, '对话库存大屏'), presentation: { mode: 'industrial', width: 1920, height: 1080 } } } }),
        () => { generated = last; return { name: 'artifact_validate', input: { artifactId: last.id, versionId: last.version.id } } },
      ],
      edit: [
        () => ({ name: 'artifact_read', input: { artifactId: generated.id } }),
        () => ({ name: 'artifact_patch_draft', input: { artifactId: generated.id, baseVersionId: last.version.id, changes: [{ op: 'replace', path: '/title', value: '对话库存大屏 · 已修改' }, { op: 'add', path: '/theme', value: { preset: 'light' } }, { op: 'replace', path: '/widgets', value: [] }, { op: 'replace', path: '/presentation', value: { mode: 'code', html: '<h1>自由设计的库存看板</h1><strong id="qty"></strong><button id="reload">刷新</button>', css: '#canvas{padding:50px}strong{font-size:80px;color:cyan}', js: 'dashboard.onData(({data})=>{document.getElementById("qty").textContent=dashboard.rows(data.stock)[0]?.qty??"—"});document.getElementById("reload").onclick=()=>dashboard.refresh();' } }] } }),
        () => { generated = last; return { name: 'artifact_validate', input: { artifactId: last.id, versionId: last.version.id } } },
      ],
      search: [() => ({ name: 'artifact_read', input: { search: '库存' } }), () => { assert.equal(last.items.length, 1); assert.equal(last.items[0].id, generated.id) }],
    }
    return plans[mode][step++]?.()
  })
  const parent = createServer(async (req, res) => {
    if (req.url === '/ticket') {
      let raw = ''; for await (const chunk of req) raw += chunk
      const data = JSON.parse(raw), ticket = await f.ticket(undefined, { embed_nonce: data.embed_nonce, code_challenge: data.code_challenge })
      res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(ticket.body)); return
    }
    res.setHeader('content-type', 'text/html')
    res.end(`<!doctype html><iframe title="DSH" allow="fullscreen" style="width:100%;height:1000px" src="${f.app.url}/embed/${f.integration.clientId}?parent_origin=${encodeURIComponent(origin)}"></iframe><script>
      addEventListener('message', async event => {
        if (event.origin !== ${JSON.stringify(f.app.url)} || event.source !== document.querySelector('iframe').contentWindow || event.data.type !== 'dsh:ready') return;
        const ticket = await fetch('/ticket', { method: 'POST', body: JSON.stringify(event.data) }).then(r => r.json());
        event.source.postMessage({ type: 'dsh:ticket', ticket: ticket.ticket, embed_nonce: event.data.embed_nonce }, event.origin);
      });</script>`)
  })
  await new Promise(resolve => parent.listen(0, resolve))
  const origin = 'http://localhost:' + parent.address().port
  const ok = async (path, body) => { const r = await f.admin.request(path, 'POST', body); assert.equal(r.status, 200, r.text); return r.body }
  try {
    f = await setup(origin)
    success(await rpc(f.admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'FAKE_CHAT_MODEL' }))
    success(await rpc(f.admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'analytics', name: 'Analytics fixture', maxTokens: 4096 }] } }))
    success(await rpc(f.admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'analytics', reasoningEffort: 'off' } }))
    const mcp = await command(f.admin, 'mcp.save', { tenantId: f.tenantId, name: '对话数据', serverName: 'chatdata', url: remote.url, transport: 'streamable-http' })
    const source = await ok('/gooci/analytics/sources?tenantId=' + f.tenantId, { name: '租户库存', config: { kind: 'mcp', mcpResourceId: mcp.id, dialect: 'sqlite', readOnly: true, dataScope: 'tenant', operations: { executeQuery: { toolResourceId: mcp.toolIds[0], sqlArgument: 'sql' } } } })
    const solution = await ok('/gooci/analytics/solutions?tenantId=' + f.tenantId, { sourceId: source.id, name: 'AI 大屏 · 对话测试' })
    const otherSolution = await ok('/gooci/analytics/solutions?tenantId=' + f.tenantId, { sourceId: source.id, name: '其他分析方案' })
    for (const s of [solution, otherSolution]) await ok('/gooci/analytics/roles?tenantId=' + f.tenantId, { roleId: f.tenantId + ':member', solutionVersionId: s.id, actions: ['source:explore', 'dataset:author', 'dataset:execute-bound', 'artifact:create', 'artifact:edit', 'artifact:view'] })
    await ok('/gooci/integrations', { ...f.payload, solutions: [f.solution.id, solution.id, otherSolution.id] })
    const { chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')
    browser = await chromium.launch({ headless: true, executablePath: '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', args: ['--test-third-party-cookie-phaseout'] })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1100 }, locale: 'zh-CN' })
    page = await context.newPage(); page.setDefaultTimeout(12000); page.on('pageerror', error => errors.push(error.message))
    page.on('request', request => {
      if (request.url().endsWith('/api/session/prompt')) prompts.push(request.postDataJSON().payload.args.request)
      if (/\/gooci\/(analytics|artifacts)\//.test(new URL(request.url()).pathname)) requests.push({ bearer: request.headers().authorization?.startsWith('Bearer '), cookie: Boolean(request.headers().cookie) })
    })
    await page.goto(origin)
    const frame = page.frameLocator('iframe[title="DSH"]')
    await frame.getByTitle('选择新任务使用的 Agent 预设', { exact: true }).click()
    await frame.getByRole('menuitem', { name: /AI 大屏 · 对话测试/ }).click()
    const composer = frame.locator('[role="textbox"][contenteditable="true"]')
    await composer.fill('CHAT_CREATE 创建库存记录数大屏。')
    await composer.press('Enter')
    const cards = frame.getByRole('region', { name: '对话大屏', exact: true })
    await cards.getByRole('article', { name: '对话库存大屏', exact: true }).waitFor({ timeout: 25000 })
    await eventually(() => generated && step >= 6)
    assert.deepEqual(model.errors, []); assert.ok(model.calls.some(c => JSON.stringify(c.system).includes('用户可在新对话直接选择本方案')))
    assert.ok(model.calls.some(c => JSON.stringify(c.system).includes('dashboard.onData')), 'the model receives the design SDK contract')
    await cards.getByRole('button', { name: '预览与操作', exact: true }).click()
    const dialog = frame.getByRole('dialog', { name: '对话大屏预览与操作', exact: true }), preview = dialog.frameLocator('iframe[title="大屏预览"]')
    assert.ok((await dialog.boundingBox()).width > 800, 'dashboard uses a wide preview, not the default narrow form dialog')
    await preview.getByRole('heading', { name: '对话库存大屏', exact: true }).waitFor()
    await preview.frameLocator('.gd-canvas').locator('.ind-value').filter({ hasText: '2' }).waitFor()
    assert.equal(await dialog.getByRole('button', { name: '发布此版本', exact: true }).count(), 0)
    await preview.getByRole('button', { name: '刷新数据', exact: true }).click()
    await preview.getByRole('status').filter({ hasText: '数据已更新' }).waitFor()
    await dialog.getByRole('button', { name: '返回对话', exact: true }).click()
    mode = 'edit'; step = 0
    await cards.getByRole('button', { name: '继续修改', exact: true }).click()
    await cards.getByRole('textbox', { name: '大屏修改要求', exact: true }).fill('CHAT_EDIT 改成浅色，标题加“已修改”。')
    await cards.getByRole('button', { name: '发送到当前对话', exact: true }).click()
    const edited = cards.getByRole('article', { name: '对话库存大屏 · 已修改', exact: true })
    await edited.waitFor({ timeout: 20000 }); await eventually(() => step >= 4)
    assert.equal(new Set(prompts.map(p => p.sessionId)).size, 1, 'card sends edits into the current session')
    const sessionId = prompts[0].sessionId
    await edited.getByRole('button', { name: '预览与操作', exact: true }).click()
    await preview.getByRole('heading', { name: '对话库存大屏 · 已修改', exact: true }).waitFor()
    assert.equal(await preview.locator('body').getAttribute('data-theme'), 'light')
    await preview.frameLocator('.gd-canvas').locator('#qty').filter({ hasText: '2' }).waitFor()
    await preview.frameLocator('.gd-canvas').getByRole('button', { name: '刷新', exact: true }).click()
    await preview.getByRole('status').filter({ hasText: '数据已更新' }).waitFor()
    await dialog.getByRole('button', { name: '返回对话', exact: true }).click()
    // An accessible artifact owned by the same user, but in another scheme,
    // must not appear in the conversation's current-scheme search results.
    const embedded = page.frames().find(frame => frame.url().includes('/embed/'))
    await embedded.evaluate(async ({ source, otherSolution, spec }) => {
      const post = async (path, body) => { const r = await fetch('/gooci/analytics/' + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }); const d = await r.json(); if (!r.ok) throw Error(d.message); return d }
      const dataset = await post('datasets', { solutionVersionId: otherSolution.id, sourceVersionId: source.currentVersionId, name: '另一份库存', queryDefinition: { kind: 'sql', sql: 'SELECT COUNT(*) AS qty FROM inventory' }, semantics: { description: '记录数', confirmed: true } })
      spec.datasets[0].datasetVersionId = dataset.id
      await post('artifacts', { solutionVersionId: otherSolution.id, spec })
    }, { source, otherSolution, spec: dashboardSpec('', '库存 · 其他方案') })
    mode = 'search'; step = 0
    await composer.fill('CHAT_SEARCH 查找我已有的库存大屏。'); await composer.press('Enter')
    await eventually(() => step >= 2); assert.deepEqual(model.errors, [])
    assert.equal(await cards.getByRole('article', { name: '库存 · 其他方案', exact: true }).count(), 0)
    await page.reload()
    // Embed navigation restores the existing native session and replays metadata.
    await cards.getByRole('article', { name: '对话库存大屏 · 已修改', exact: true }).last().waitFor({ timeout: 15000 })
    assert.equal(new Set(prompts.map(p => p.sessionId)).size, 1)
    assert.equal(prompts[0].sessionId, sessionId)
    assert.equal((await context.cookies(f.app.url)).length, 0)
    assert.ok(requests.length > 0 && requests.every(r => r.bearer && !r.cookie))
    assert.deepEqual(errors, [])
    await mkdir('.artifacts/analytics', { recursive: true }); await page.screenshot({ path: '.artifacts/analytics/chat-flow.png', fullPage: true })
  } catch (error) {
    await mkdir('.artifacts/analytics', { recursive: true }); await page?.screenshot({ path: '.artifacts/analytics/chat-failure.png', fullPage: true }).catch(() => {})
    error.message += '\n' + JSON.stringify({ mode, step, errors, modelErrors: model.errors, lastResult: model.calls.at(-1) && modelResults(model.calls.at(-1)).at(-1) }); throw error
  } finally {
    await browser?.close(); await f?.close(); await model.close(); await remote.close()
    await new Promise(resolve => { parent.close(resolve); parent.closeAllConnections() })
  }
})
