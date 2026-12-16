import test from 'node:test'
import assert from 'node:assert/strict'
import { access, mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { startApp, client } from './helpers.mjs'
import { rpc, success, eventually } from './native-fixtures.mjs'
import { harnessRoot } from '../scripts/profile.mjs'
import { dataMcp, plannedModel, modelResults, dashboardSpec } from './analytics-fixtures.mjs'

// Only the model transport is scripted; setup and generation use the actual DSH UI,
// session runtime, authorization, MCP transport, dataset store and artifact player.
test('fresh install UI: MCP → verified lowcode source → bound scheme → role → native AI session → dashboard', { timeout: 120000 }, async t => {
  const executablePath = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
  let chromium
  try { await access(executablePath); ({ chromium } = createRequire(join(harnessRoot, 'apps/web/package.json'))('playwright')) } catch { t.skip('Requires Chrome and Playwright'); return }
  const home = await mkdtemp(join(tmpdir(), 'gooci-onboarding-')), password = 'onboarding-test-password', remote = await dataMcp({ lowcode: true })
  let app, browser, page, generated, sourceVersionId, step = 0
  const errors = [], model = await plannedModel(body => {
    if (!body.tools?.some(t => t.name === 'data_source_list') || !JSON.stringify(body.messages).includes('ONBOARDING_FLOW')) return undefined
    const results = modelResults(body), last = results.at(-1)
    return [
      () => ({ name: 'data_source_list', input: {} }),
      () => { sourceVersionId = last[0].sourceVersionId; return { name: 'analysis_checkpoint', input: { status: 'running', stage: 'discover', checkpoint: { requirement: '物料库存记录数' } } } },
      () => ({ name: 'data_catalog_search', input: { sourceVersionId, search: '库存' } }),
      () => { assert.equal(last.items.length, 1); return { name: 'data_entity_describe', input: { sourceVersionId, entity: last.items[0].name } } },
      () => { assert.equal(last.rows.length, 2); assert.doesNotMatch(JSON.stringify(last), /ξ/); return { name: 'dataset_save_version', input: { name: '库存记录数', sourceVersionId, queryDefinition: { kind: 'sql', sql: 'SELECT COUNT(*) AS qty FROM inventory' }, semantics: { description: '当前租户库存表记录数，不代表物料数量', confirmed: true, grain: '记录', timezone: 'Asia/Shanghai' } } } },
      () => ({ name: 'artifact_create_draft', input: { spec: dashboardSpec(last.id, '库存记录看板') } }),
      () => { generated = last; return { name: 'artifact_validate', input: { artifactId: last.id, versionId: last.version.id } } },
      () => ({ name: 'analysis_checkpoint', input: { id: results.find(r => r.stage === 'discover').id, expectedRevision: 1, status: 'succeeded', stage: 'ready', checkpoint: { artifactId: generated.id } } }),
    ][step++]?.()
  })
  try {
    app = await startApp(home, { GOOCI_ADMIN_PASSWORD: password })
    const admin = client(app); assert.equal((await admin.request('/auth/login', 'POST', { username: 'admin', password })).status, 200)
    success(await rpc(admin, 'credentials/set', { ref: 'DEEPSEEK_API_KEY', value: 'ONBOARDING_TEST_KEY' }))
    success(await rpc(admin, 'settings/update', { ns: 'llm-deepseek', patch: { baseURL: model.url, models: [{ id: 'analytics', name: 'Analytics fixture', maxTokens: 4096 }] } }))
    success(await rpc(admin, 'settings/update', { ns: 'agent-default-model', patch: { provider: 'deepseek-official', model: 'analytics', reasoningEffort: 'off' } }))
    browser = await chromium.launch({ headless: true, executablePath })
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'zh-CN' })
    page = await context.newPage(); page.on('pageerror', error => errors.push(error.message))
    await page.goto(app.url + '/login'); await page.getByRole('button', { name: '超级管理员', exact: true }).click()
    await page.getByRole('textbox', { name: '账号', exact: true }).fill('admin'); await page.getByRole('textbox', { name: '密码', exact: true }).fill(password)
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await page.getByRole('button', { name: '配置中心', exact: true }).click()
    const panel = page.getByRole('region', { name: '配置中心', exact: true })
    await panel.getByRole('tab', { name: '资源管理', exact: true }).click(); await panel.getByRole('button', { name: '新增 MCP', exact: true }).click()
    let dialog = page.getByRole('dialog', { name: '新增 MCP', exact: true })
    await dialog.getByLabel('名称', { exact: true }).fill('低代码数据')
    await dialog.getByLabel('MCP 命名空间', { exact: true }).fill('lowcode')
    await dialog.getByLabel('MCP 服务地址', { exact: true }).fill(remote.url)
    await dialog.getByLabel('请求头 JSON', { exact: true }).fill('{"X-Enterprise-Id":"SYSTEM"}')
    await dialog.getByRole('button', { name: '保存并发现工具', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('article', { name: '低代码数据', exact: true }).waitFor()
    // An ordinary scheme named AI 大屏 v1 is deliberately insufficient.
    await panel.getByRole('tab', { name: '租户管理', exact: true }).click(); await panel.getByRole('button', { name: '管理 系统管理', exact: true }).click()
    await panel.getByRole('tab', { name: '租户方案', exact: true }).click(); await panel.getByRole('button', { name: '发布租户方案', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '发布方案版本', exact: true })
    await dialog.getByLabel('名称', { exact: true }).fill('AI 大屏 v1')
    await dialog.getByLabel('业务预设', { exact: true }).click(); await page.getByRole('menuitem').first().click()
    await dialog.getByLabel('业务指令', { exact: true }).fill('始终说明统计范围。')
    await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await panel.getByRole('tab', { name: '业务角色', exact: true }).click(); await panel.getByRole('button', { name: '创建角色', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '创建业务角色', exact: true }); await dialog.getByLabel('名称', { exact: true }).fill('大屏作者'); await dialog.getByRole('button', { name: '保存', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await page.getByRole('button', { name: '应用', exact: true }).click(); await page.getByRole('button', { name: '打开AI 大屏', exact: true }).click()
    await page.getByRole('tab', { name: '数据源中心', exact: true }).click()
    await page.getByText('先为下方数据源创建分析方案，或绑定已有业务方案。', { exact: true }).waitFor()
    assert.equal(await page.getByRole('button', { name: '保存角色授权', exact: true }).isDisabled(), true)
    await page.getByRole('button', { name: '新增 MCP 数据源', exact: true }).click(); await page.getByRole('textbox', { name: '名称', exact: true }).fill('低代码业务数据')
    await page.getByRole('button', { name: 'MCP 连接', exact: true }).click(); await page.getByRole('menuitem', { name: '低代码数据', exact: true }).click()
    await page.getByText('已识别低代码 MCP', { exact: false }).waitFor()
    await page.getByRole('checkbox', { name: '上游使用只读账号，并已隔离当前租户的数据', exact: true }).check()
    await page.getByRole('button', { name: '验证并保存', exact: true }).click()
    await page.getByRole('alert').filter({ hasText: 'MCP 鉴权上下文未声明只读' }).waitFor()
    assert.equal((await admin.request('/gooci/analytics/sources?manage=true')).body.items.length, 0)
    await page.getByRole('button', { name: '只读策略', exact: true }).click(); await page.getByRole('menuitem', { name: '仅本应用网关强制只读', exact: true }).click()
    await page.getByRole('button', { name: '验证并保存', exact: true }).click(); await page.getByRole('heading', { name: '低代码业务数据', exact: true }).waitFor()
    await page.getByText('已验证：工具契约、上游身份、数据库范围、只读查询、实体目录、物理字段 · 上游租户：SYSTEM', { exact: true }).waitFor()
    const ordinary = (await admin.request('/gooci/rbac/tenant')).body.solutions.find(s => s.name === 'AI 大屏 v1')
    const workspace = success(await rpc(admin, 'workspace/initializeDefault')).workspace
    const ordinarySession = success(await rpc(admin, 'session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + ordinary.id } })).sessionId
    success(await rpc(admin, 'session/prompt', { request: { sessionId: ordinarySession, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: 'ORDINARY_CONTEXT 你好' }] } }))
    await eventually(() => model.calls.some(c => c.tools?.length && JSON.stringify(c.messages).includes('ORDINARY_CONTEXT')), 10000)
    const ordinaryCall = model.calls.find(c => c.tools?.length && JSON.stringify(c.messages).includes('ORDINARY_CONTEXT'))
    assert.ok(!ordinaryCall.tools.some(t => /^(data_source_list|data_catalog_search|artifact_|dataset_|analysis_checkpoint)/.test(t.name)), 'ordinary superadmin schemes do not advertise unbound analysis tools')
    await page.getByRole('button', { name: '创建分析方案', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '创建分析方案', exact: true })
    await dialog.getByRole('button', { name: '方案方式', exact: true }).click(); await page.getByRole('menuitem', { name: '绑定已有方案：AI 大屏 v1', exact: true }).click()
    await dialog.getByRole('button', { name: '创建并绑定', exact: true }).click(); await dialog.waitFor({ state: 'hidden' })
    await page.getByText('AI 大屏 v1 · v2', { exact: true }).first().waitFor()
    await page.getByRole('button', { name: '角色', exact: true }).click(); await page.getByRole('menuitem', { name: '大屏作者', exact: true }).click()
    await page.getByRole('button', { name: '创作者能力', exact: true }).click(); await page.getByRole('button', { name: '保存角色授权', exact: true }).click()
    await page.getByRole('status').filter({ hasText: '角色分析能力已更新' }).waitFor()
    await mkdir('.artifacts/analytics', { recursive: true })
    for (const theme of ['light', 'dark']) { await page.emulateMedia({ colorScheme: theme }); await page.screenshot({ path: `.artifacts/analytics/onboarding-${theme}.png`, fullPage: true }) }
    await page.emulateMedia({ colorScheme: 'light' })
    await page.getByRole('button', { name: '开始 AI 分析', exact: true }).click()
    await page.getByRole('textbox', { name: '描述你的分析目标', exact: true }).fill('ONBOARDING_FLOW 创建库存记录数看板，统计当前租户库存表全部记录，不代表物料数量。')
    await page.getByRole('button', { name: '开始 AI 分析', exact: true }).click()
    await eventually(async () => (await admin.request('/gooci/analytics/runs')).body.items.some(r => r.status === 'succeeded'), 25000)
    assert.ok(generated?.id); assert.deepEqual(model.errors, [])
    const calls = model.calls.filter(c => c.tools?.some(t => t.name === 'data_source_list') && JSON.stringify(c.messages).includes('ONBOARDING_FLOW'))
    assert.ok(calls.length >= 8); assert.ok(calls.every(c => !(c.tools ?? []).some(t => /^(mcp__|bash$|write$|skill$|glob$|subagent$)/.test(t.name))))
    assert.ok(calls.some(c => JSON.stringify(c.system).includes('通用数据分析与大屏助手')))
    assert.ok(remote.calls.every(c => !/information_schema|ξ/.test(c.arguments?.sql ?? '')))
    await page.getByRole('button', { name: '应用', exact: true }).click(); await page.getByRole('tab', { name: '产物中心', exact: true }).click()
    await page.getByRole('button', { name: '查看大屏', exact: true }).click()
    const frame = page.frameLocator('iframe[title="大屏预览"]')
    await frame.getByRole('heading', { name: '库存记录看板', exact: true }).waitFor(); await frame.getByText('2', { exact: true }).waitFor()
    await page.getByRole('button', { name: '发布此版本', exact: true }).click(); await page.getByRole('link', { name: '打开发布链接', exact: true }).waitFor()
    await frame.locator('.gd-metric').first().waitFor()
    await page.screenshot({ path: '.artifacts/analytics/onboarding-generated.png', fullPage: true })
    const tenant = (await admin.request('/gooci/rbac/tenant')).body, bound = tenant.solutions.find(s => s.manifest.analytics)
    assert.equal(bound.version, 2); assert.equal(bound.manifest.instructions, '始终说明统计范围。')
    assert.ok(tenant.roles.find(r => r.name === '大屏作者').analytics.some(c => c.solutionVersionId === bound.id))
    assert.deepEqual(errors, [])
  } catch (error) {
    await mkdir('.artifacts/analytics', { recursive: true }); await page?.screenshot({ path: '.artifacts/analytics/onboarding-failure.png', fullPage: true }).catch(() => {})
    error.message += '\n' + JSON.stringify({ step, errors, modelErrors: model.errors, lastResult: model.calls.at(-1) && modelResults(model.calls.at(-1)).at(-1), messages: model.calls.at(-1)?.messages?.slice(-6), toolNames: model.calls[0]?.tools?.map(t => t.name) }); throw error
  } finally { await browser?.close(); await app?.close(); await remote.close(); await model.close(); await rm(home, { recursive: true, force: true }) }
})
