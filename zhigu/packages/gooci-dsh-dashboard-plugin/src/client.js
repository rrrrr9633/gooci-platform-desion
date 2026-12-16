window.__ModuleLoader__.load({ id: '@gooci/dsh-dashboard-plugin', factory(require) {
  const React = require('react'), h = React.createElement, API = '/gooci/analytics'
  const { Button, Input, Modal } = require('@deepseek-ai/dsh-client-ui-primitives')
  const { Select } = require('@gooci/dsh-apps-plugin')
  async function api(path, method = 'GET', body) {
    const response = await fetch(path.startsWith('/') ? path : API + '/' + path, { method, ...(body === undefined ? {} : { headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }) })
    const result = await response.json()
    if (!response.ok) throw Error(result.message || '操作失败')
    if (method !== 'GET') window.dispatchEvent(new Event('gooci:access-changed'))
    return result
  }
  async function rpc(method, args) {
    const result = (await api('/api/' + method, 'POST', { type: 'client-request', rpcId: crypto.randomUUID(), method, payload: { args } })).result
    if (!result?.ok) throw Error(result?.error?.message || '无法创建原生分析会话。')
    return result.value
  }
  const labels = { 'source:explore': '探索数据', 'dataset:author': '编写查询', 'dataset:execute-bound': '执行大屏查询', 'artifact:create': '创建大屏', 'artifact:view': '观看', 'artifact:edit': '编辑', 'artifact:publish': '发布', 'artifact:share': '分享', 'artifact:copy': '复制', 'artifact:archive': '归档', 'artifact:delete': '删除' }
  const field = (label, input) => h('label', null, label, React.cloneElement(input, { 'aria-label': input.props['aria-label'] ?? label }))
  const button = (text, onClick, disabled, cls) => h(Button, { type: 'button', variant: cls === 'gd-primary' ? 'primary' : 'outline', onClick, disabled }, text)
  const select = (value, onChange, items, label) => h(Select, { value, onChange, items, 'aria-label': label })
  // One turn owns its dashboard cards. Replayed/prepended events use the same
  // reducer; no model prose parsing or transcript-wide scans are needed.
  const dashboardNode = {
    kind: 'gooci-dashboard',
    match: { 'tool/result': event => {
      const value = event.data.meta?.goociDashboard
      return !event.data.message?.isError && Array.isArray(value?.items)
        ? { id: String(event.data.turn), role: 'start' } : null
    } },
    start: (_context, match) => ({ ...match.event.data.meta.goociDashboard, turn: match.event.data.turn }),
    update: (context, match) => {
      const next = match.event.data.meta.goociDashboard
      const items = new Map(context.state.items.map(item => [item.id, item]))
      for (const item of next.items) items.set(item.id, item)
      return { ...next, turn: context.state.turn, items: [...items.values()] }
    },
    publication: () => 'immediate',
    buildLocationData: (context, scope) => scope === 'turn' && context.state
      ? { kind: 'turn', turn: context.state.turn, key: 'gooci-dashboard', value: context.state } : null,
  }
  function useAction() {
    const [busy, setBusy] = React.useState(false), [error, setError] = React.useState(''), [notice, setNotice] = React.useState('')
    const locked = React.useRef(false)
    const run = async (fn, message = '') => { if (locked.current) return; locked.current = true; setBusy(true); setError(''); setNotice(''); try { await fn(); setNotice(message) } catch (e) { setError(e.message) } finally { locked.current = false; setBusy(false) } }
    return { busy, run, feedback: h(React.Fragment, null, error && h('p', { role: 'alert', className: 'gd-error' }, error), notice && h('p', { role: 'status', className: 'gd-success' }, notice)) }
  }
  function SourceEditor({ source, resources, saved, close, request = api }) {
    const c = source?.version.config, [mcp, setMcp] = React.useState(c?.mcpResourceId ?? ''), [tool, setTool] = React.useState(c?.operations.executeQuery.toolResourceId ?? '')
    const [extra, setExtra] = React.useState(JSON.stringify(c ?? { kind: 'mcp', dialect: 'mysql', operations: { executeQuery: { sqlArgument: 'sql', args: {} } }, catalogScope: [], tableAllowlist: [] }, null, 2))
    const [readOnlyMode, setReadOnlyMode] = React.useState(c?.readOnlyMode ?? 'upstream')
    const tools = resources.filter(r => r.kind === 'tool' && r.config.mcpId === mcp && !r.disabled)
    const lowcode = ['execute_sql', 'search_metadata', 'get_table_fields', 'get_current_auth_context'].every(name => tools.some(r => r.config.rawName === name))
    const a = useAction()
    const submit = e => {
      e.preventDefault(); const f = new FormData(e.currentTarget)
      void a.run(async () => {
        const config = JSON.parse(extra)
        config.kind = 'mcp'; config.mcpResourceId = mcp; config.dialect = f.get('dialect'); config.readOnly = f.get('readonly') === 'on'; config.dataScope = 'tenant'; config.readOnlyMode = readOnlyMode; config.profile = lowcode ? 'lowcode' : 'generic'
        config.operations = { ...config.operations, executeQuery: { ...config.operations?.executeQuery, toolResourceId: tool } }
        const result = await request('sources', 'POST', { id: source?.id, expectedRevision: source?.revision, name: f.get('name'), config }); await saved(result); close()
      })
    }
    return h('div', { className: 'gd-card' }, h('h2', null, source ? '创建数据源新版本' : '接入 MCP 数据源'),
      h('p', { className: 'gd-muted' }, '复用已授权的 MCP 连接和凭证。选择连接后自动识别低代码 MCP。超级管理员选用平台 MCP 时，验证成功后同时授权给当前租户。保存前检查身份、实体目录、物理字段和只读查询。'),
      h('form', { className: 'gd-form', onSubmit: submit },
        field('名称', h(Input, { name: 'name', required: true, maxLength: 120, defaultValue: source?.name })),
        h('div', { className: 'gd-columns' }, field('MCP 连接', select(mcp, value => { setMcp(value); setTool(resources.find(r => r.kind === 'tool' && r.config.mcpId === value && r.config.rawName === 'execute_sql' && !r.disabled)?.id ?? '') }, resources.filter(r => r.kind === 'mcp' && !r.disabled), 'MCP 连接')),
          field('SQL 查询工具', select(tool, setTool, resources.filter(r => r.kind === 'tool' && r.config.mcpId === mcp && !r.disabled), 'SQL 查询工具'))),
        lowcode && h('p', { role: 'status', className: 'gd-note' }, '已识别低代码 MCP：自动映射实体搜索、物理字段、SQL 查询和鉴权上下文。'),
        field('SQL 方言', h(Select, { name: 'dialect', defaultValue: c?.dialect ?? 'mysql', items: ['mysql', 'postgresql', 'sqlite'].map(v => ({ id: v, name: v })) })),
        field('只读策略', select(readOnlyMode, setReadOnlyMode, [{ id: 'upstream', name: '上游只读 + 本应用网关只读' }, { id: 'gateway', name: '仅本应用网关强制只读' }], '只读策略')),
        readOnlyMode === 'gateway' && h('p', { className: 'gd-note' }, '此策略只限制 AI 大屏中的查询。上游账号可能仍有写权限；其他 MCP 使用场景不受此设置约束。'),
        h('label', { className: 'gd-check' }, h('input', { type: 'checkbox', name: 'readonly', required: true, defaultChecked: c?.readOnly }), readOnlyMode === 'gateway' ? '确认仅通过本应用执行只读查询，并已在上游隔离当前租户的数据' : '上游使用只读账号，并已隔离当前租户的数据'),
        h('details', null, h('summary', null, '工具参数、结果映射和访问范围'), h('p', null, '通用 MCP 可配置 listEntities / describeEntity；未配置时通过 SQL 读取系统字典。低代码 MCP 自动使用物理元数据工具，不读取系统表。resultPath 和 columnsPath 为点分路径，args 为固定参数。'), field('适配器配置 JSON', h('textarea', { className: 'gd-json', value: extra, onChange: e => setExtra(e.target.value) }))),
        a.feedback, h('div', { className: 'gd-actions' }, h(Button, { variant: 'primary', type: 'submit', disabled: a.busy || !mcp || !tool }, a.busy ? '正在验证连接…' : '验证并保存'), button('取消', close, a.busy))))
  }
  function SolutionEditor({ source, solutions, saved, close, request = api }) {
    const [existing, setExisting] = React.useState('new'), a = useAction()
    const latest = solutions.filter(s => !s.disabled && !solutions.some(other => other.solutionId === s.solutionId && other.version > s.version))
    return h(Modal, { open: true, title: '创建分析方案', closeLabel: '关闭', className: 'gd-panel', onClose: () => { if (!a.busy) close() } },
      h('form', { className: 'gd-form', onSubmit: e => { e.preventDefault(); const f = new FormData(e.currentTarget); void a.run(async () => { const result = await request('solutions', 'POST', { sourceId: source.id, name: f.get('name'), ...(existing && existing !== 'new' ? { solutionId: existing } : {}) }); await saved(result); close() }) } },
        h('p', null, '绑定数据源「' + source.name + '」的当前版本，自动配置分析指令和受控工具。普通业务预设仅修改名称不会获得这些能力。'),
        field('方案方式', select(existing, setExisting, [{ id: 'new', name: '新建分析方案' }, ...latest.map(s => ({ id: s.solutionId, name: '绑定已有方案：' + s.name }))], '方案方式')),
        field('分析方案名称', h(Input, { key: existing, name: 'name', required: true, maxLength: 120, defaultValue: latest.find(s => s.solutionId === existing)?.name ?? source.name + ' · 通用分析' })),
        existing && existing !== 'new' && h('p', { className: 'gd-note' }, '将发布新的分析版本，保留业务指令，使用本应用的受控分析工具。原版本和已有会话保留；角色需授予新版本。'),
        a.feedback, h('div', { className: 'gd-actions' }, button('取消', close, a.busy), h(Button, { type: 'submit', variant: 'primary', disabled: a.busy }, a.busy ? '正在创建…' : '创建并绑定'))))
  }
  function Sources({ boot, refreshBoot }) {
    const [tenantId, setTenantId] = React.useState(boot.tenantId), [tenants, setTenants] = React.useState([]), [error, setError] = React.useState('')
    React.useEffect(() => {
      if (!boot.platform) return
      let active = true
      api('/gooci/rbac/platform').then(data => { if (active) setTenants(data.tenants.filter(t => !t.disabled).map(t => ({ id: t.tenantId, name: t.name }))) }).catch(e => { if (active) setError(e.message) })
      return () => { active = false }
    }, [boot.platform])
    return h(React.Fragment, null,
      boot.platform && h('div', { className: 'gd-top' }, field('管理租户', select(tenantId, setTenantId, tenants, '大屏管理租户')), h('p', { className: 'gd-muted' }, '数据源、分析方案和角色授权保存到所选租户；切换管理租户不会切换当前登录身份。')),
      error && h('p', { role: 'alert', className: 'gd-error' }, error),
      h(TenantSources, { key: tenantId, tenantId, boot, refreshBoot }))
  }
  function TenantSources({ boot, refreshBoot, tenantId }) {
    const [items, setItems] = React.useState([]), [view, setView] = React.useState({ resources: [], roles: [], solutions: [] }), [editing, setEditing] = React.useState(null), [binding, setBinding] = React.useState(null), [role, setRole] = React.useState(''), [solution, setSolution] = React.useState(''), [actions, setActions] = React.useState([])
    const a = useAction()
    const request = (path, method, body) => api(path + (path.includes('?') ? '&' : '?') + 'tenantId=' + encodeURIComponent(tenantId), method, body)
    const reload = async () => { const [sources, tenant, options] = await Promise.all([request('sources?manage=true'), request('/gooci/rbac/tenant'), request('source-options')]); setItems(sources.items); setView({ ...tenant, resources: options.resources }); await refreshBoot() }
    React.useEffect(() => { void a.run(reload) }, [])
    const solutions = view.solutions.filter(s => !s.disabled && s.tenantId === tenantId && s.manifest.analytics)
    const choose = (r, s) => { setRole(r); setSolution(s); setActions((view.roles.find(x => x.id === r)?.analytics ?? []).filter(x => x.solutionVersionId === s).map(x => x.action)) }
    const reason = !solutions.length ? '先为下方数据源创建分析方案，或绑定已有业务方案。' : !view.roles.length ? '当前租户没有角色，请先在「配置中心」创建角色。' : !role ? '请选择要授权的角色。' : !solution ? '请选择分析方案版本。' : ''
    return h(React.Fragment, null,
      h('ol', { className: 'gd-steps', 'aria-label': '接入步骤' }, ...['配置 MCP 连接', '验证数据源', '绑定分析方案', '授权角色 / 管理员试用'].map((label, index) => h('li', { key: label }, h('strong', null, (index + 1) + '. '), label))),
      h('div', { className: 'gd-top' }, h('p', null, 'MCP 连接在「配置中心」配置。数据源、分析方案绑定和分析能力由本应用管理。'), button('新增 MCP 数据源', () => setEditing({}), a.busy, 'gd-primary')), a.feedback,
      editing && h(SourceEditor, { key: editing.id ?? 'new', source: editing.id ? editing : undefined, resources: view.resources, request, saved: reload, close: () => setEditing(null) }),
      binding && h(SolutionEditor, { source: binding, solutions: view.solutions.filter(s => s.tenantId === tenantId), request, saved: async result => { await reload(); choose(role, result.id) }, close: () => setBinding(null) }),
      !items.length && h('p', { className: 'gd-note' }, '尚未接入数据源。先在「配置中心」中添加 MCP，并将连接及查询工具授权给当前租户。'),
      ...items.map(s => h('section', { className: 'gd-card', key: s.id }, h('h2', null, s.name), h('p', null, `${s.version.config.profile === 'lowcode' ? '低代码 MCP' : 'MCP'} · ${s.version.config.dialect} · 版本 ${s.version.version} · ${s.disabled ? '已停用' : '已启用'}`),
        s.version.config.validation && h('div', null, h('p', { className: 'gd-muted' }, '已验证：' + s.version.config.validation.checks.join('、') + (s.version.config.validation.upstreamTenant ? ' · 上游租户：' + s.version.config.validation.upstreamTenant : '')), ...s.version.config.validation.warnings.map(w => h('p', { className: 'gd-note', key: w }, w))),
        h('div', { className: 'gd-actions' },
          button('配置新版本', () => setEditing(s), a.busy), button(s.disabled ? '启用' : '停用', () => a.run(async () => { await request('sources/' + s.id + '/status', 'POST', { disabled: !s.disabled }); await reload() }), a.busy),
          button('查看影响范围', () => a.run(async () => { const result = await request('sources/' + s.id + '/dependencies'); window.alert(result.items.length ? result.items.map(x => x.title).join('\n') : '当前版本没有绑定产物。') }), a.busy),
          button('创建分析方案', () => setBinding(s), a.busy || s.disabled)),
        ...solutions.filter(v => v.manifest.analytics.dataSources.some(ref => ref.sourceId === s.id)).map(v => h('div', { className: 'gd-top gd-bound-solution', key: v.id }, h('span', null, v.name + ' · v' + v.version), h('div', { className: 'gd-actions' }, button('选择此方案授权', () => choose(role, v.id)), boot.solutions.some(b => b.id === v.id && b.available && boot.creationCapabilities.every(c => b.capabilities.includes(c))) && button('开始 AI 分析', () => actionsUI.analysis(v.id))))))),
      h('section', { className: 'gd-card' }, h('h2', null, '角色分析能力'),
        h('p', null, boot.platform ? '超级管理员可直接使用已绑定的分析方案，无需给自己授予角色能力。普通租户用户需在此授予方案和能力。' : '选择角色和分析方案版本，一次保存方案使用权与分析能力。分享产物不会扩大数据源权限。'),
        h('div', { className: 'gd-columns' }, field('角色', select(role, v => choose(v, solution), view.roles, '角色')), field('分析方案', select(solution, v => choose(role, v), solutions.map(s => ({ ...s, name: s.name + ' · v' + s.version })), '授权分析方案'))),
        h('div', { className: 'gd-actions', style: { margin: '12px 0' } }, button('创作者能力', () => setActions(boot.capabilities)), button('只读观看能力', () => setActions(['dataset:execute-bound', 'artifact:view'])), button('清除能力', () => setActions([]))),
        h('div', { className: 'gd-capabilities' }, ...boot.capabilities.map(c => h('label', { key: c }, h('input', { type: 'checkbox', checked: actions.includes(c), onChange: e => setActions(e.target.checked ? [...actions, c] : actions.filter(x => x !== c)) }), ' ' + (labels[c] ?? c)))),
        reason && h('p', { className: 'gd-note', role: 'status' }, reason),
        button('保存角色授权', () => a.run(async () => { await request('roles', 'POST', { roleId: role, solutionVersionId: solution, actions }); await reload() }, '角色分析能力已更新。'), a.busy || Boolean(reason), 'gd-primary')))
  }
  function Analysis({ boot, start, resume }) {
    const choices = boot.solutions.filter(s => s.available && boot.creationCapabilities.every(cap => s.capabilities.includes(cap))), [selectedSolution, setSolution] = React.useState(actionsUI.selectedSolution ?? choices[0]?.id ?? ''), [source, setSource] = React.useState(''), [sources, setSources] = React.useState([]), [runs, setRuns] = React.useState([]), a = useAction()
    const solution = choices.some(s => s.id === selectedSolution) ? selectedSolution : choices[0]?.id ?? ''
    const reload = async () => setRuns((await api('runs')).items)
    React.useEffect(() => { let active = true; setSources([]); setSource(''); if (!solution) return; api('sources?solutionVersionId=' + encodeURIComponent(solution)).then(r => { if (active) { setSources(r.items); setSource(r.items[0]?.sourceVersionId ?? '') } }).catch(e => { if (active) void a.run(() => { throw e }) }); return () => { active = false } }, [solution])
    React.useEffect(() => { void a.run(reload) }, [])
    return h(React.Fragment, null, h('h2', null, '从数据和需求生成大屏'), h('p', null, '也可以直接新建对话，选择 AI 大屏方案并描述需求。AI 会在对话中探索数据、生成大屏卡片，并继续按你的要求修改。此表单可帮助预先指定数据源。'),
      !choices.length ? h('p', { className: 'gd-note' }, '尚无可用的创作方案，请管理员授权数据源和分析能力。') : h('form', { className: 'gd-form', onSubmit: e => { e.preventDefault(); const f = new FormData(e.currentTarget); void a.run(() => start(solution, `请根据数据源 ${source} 完成以下大屏需求：\n${f.get('prompt')}\n请先探索字典；口径不明确时向我提问。请保存分析检查点和可运行的大屏草稿，并返回产物链接。`)) } },
        h('div', { className: 'gd-columns' }, field('业务方案', select(solution, setSolution, choices, '生成业务方案')), field('数据源', select(source, setSource, sources.map(s => ({ id: s.sourceVersionId, name: s.name })), '生成数据源'))),
        field('描述你的分析目标', h('textarea', { name: 'prompt', required: true, maxLength: 8000, placeholder: '例如：分析本月库存的占用、周转趋势和低库存明细。' })), h(Button, { variant: 'primary', type: 'submit', disabled: a.busy || !source }, a.busy ? '正在进入分析会话…' : '开始 AI 分析')),
      a.feedback, h('div', { className: 'gd-top', style: { marginTop: 32 } }, h('h2', null, '我的分析任务'), button('刷新进度', () => a.run(reload), a.busy)),
      ...runs.map(r => h('div', { key: r.id, className: 'gd-card' }, h('strong', null, r.requirement ?? r.title ?? '分析任务'), h('p', null, `${r.stage} · ${r.status} · ${new Date(r.updatedAt).toLocaleString()}`), h('div', { className: 'gd-actions' },
        button('继续对话', () => resume(r.sessionId), !r.sessionId), button('从检查点新建会话', () => a.run(async () => { const value = await api('runs/' + r.id); await start(r.solutionVersionId, '请根据以下分析检查点继续工作，并创建属于新会话的检查点。存在产物时先 artifact_read，不要修改旧会话任务。\n' + JSON.stringify(value.run)) }), a.busy), button('查看检查点', () => a.run(async () => { const v = await api('runs/' + r.id); window.alert(JSON.stringify(v, null, 2)) }), a.busy),
        ['running', 'pending', 'waiting_input'].includes(r.status) && button('取消任务', () => a.run(async () => { await api('runs/' + r.id + '/cancel', 'POST', { expectedRevision: r.revision }); if (r.sessionId) await rpc('session/cancel', { request: { sessionId: r.sessionId } }); await reload() }), a.busy)))))
  }
  function EmbeddedPreview({ url }) {
    const [source, setSource] = React.useState(''), [error, setError] = React.useState('')
    React.useEffect(() => {
      const controller = new AbortController()
      // Navigation cannot carry the carrier's bearer token. Load only our trusted
      // player assets through its transport; queries keep using that live transport.
      const read = async path => {
        const response = await fetch(path, { signal: controller.signal })
        if (!response.ok) throw Error('大屏预览不可访问，请刷新页面或检查当前账号权限。')
        return response.text()
      }
      void Promise.all([read(url), read(API + '/client.css'), read(API + '/player.js')]).then(([html, css, js]) => {
        if (controller.signal.aborted) return
        const doc = new DOMParser().parseFromString(html, 'text/html')
        doc.documentElement.dataset.goociPlayerUrl = new URL(url, document.baseURI).href
        const style = doc.createElement('style'); style.textContent = css
        doc.querySelector('link[rel="stylesheet"]').replaceWith(style)
        const script = doc.createElement('script'); script.textContent = js
        doc.querySelector('script[src]').replaceWith(script)
        setSource('<!doctype html>' + doc.documentElement.outerHTML)
      }).catch(e => { if (!controller.signal.aborted) setError(e.message) })
      return () => controller.abort()
    }, [url])
    if (error) return h('p', { role: 'alert', className: 'gd-error' }, error)
    if (!source) return h('p', { role: 'status' }, '正在加载大屏预览…')
    return h('iframe', { className: 'gd-preview', title: '大屏预览', srcDoc: source, allow: 'fullscreen' })
  }
  function Artifact({ item, close, refresh, start, inConversation = false }) {
    const [detail, setDetail] = React.useState(null), [versions, setVersions] = React.useState([]), [editor, setEditor] = React.useState(''), [grants, setGrants] = React.useState('[]'), [versionId, setVersionId] = React.useState(''), a = useAction()
    const load = async (vid, edit = true) => {
      let d
      try { d = await api(`artifacts/${item.id}?${edit ? 'edit=true&' : ''}${vid ? 'versionId=' + encodeURIComponent(vid) : ''}`) }
      catch (e) { if (!edit) throw e; d = await api(`artifacts/${item.id}`) }
      setDetail(d); setVersionId(d.version.id); setEditor(JSON.stringify(d.version.spec, null, 2)); setGrants(JSON.stringify(d.acl ?? [], null, 2))
      if (d.datasets) setVersions((await api(`artifacts/${item.id}/versions`)).items)
    }
    React.useEffect(() => { void a.run(() => load(item.draftVersionId)) }, [item.id])
    if (!detail) return h(React.Fragment, null, button('返回列表', close), a.feedback, h('p', null, '正在加载大屏…'))
    let parsed; try { parsed = JSON.parse(editor) } catch {}
    const change = fn => { if (!parsed) return; const next = structuredClone(parsed); fn(next); setEditor(JSON.stringify(next, null, 2)) }
    const d = detail, can = c => d.capabilities.includes('artifact:' + c), path = 'artifacts/' + item.id, editable = Boolean(d.datasets), embedded = Boolean(window.__GOOCI_EMBED__)
    const release = op => a.run(async () => { await api(path + '/' + op, 'POST', { versionId, expectedRevision: d.artifact.revision, idempotencyKey: crypto.randomUUID() }); await load(versionId, editable); await refresh() }, op === 'unpublish' ? '已下架，观看链接不再提供已发布版本。' : '发布版本已更新。')
    const save = () => a.run(async () => { const spec = JSON.parse(editor); const result = await api(path, 'PATCH', { baseVersionId: d.artifact.draftVersionId, changes: [...Object.entries(spec).filter(([k]) => !['schemaVersion', 'type'].includes(k)).map(([k, value]) => ({ op: Object.hasOwn(d.version.spec, k) ? 'replace' : 'add', path: '/' + k, value })), ...Object.keys(d.version.spec).filter(k => !['schemaVersion', 'type'].includes(k) && !Object.hasOwn(spec, k)).map(k => ({ op: 'remove', path: '/' + k }))] }); await load(result.version.id); await refresh() }, '已保存新草稿；已发布版本保持可用。')
    return h(React.Fragment, null, h('div', { className: 'gd-top' }, h('div', null, h('h2', null, d.artifact.title), h('small', null, `版本 ${d.version.version} · ${d.artifact.publishedVersionId === versionId ? '已发布' : '草稿 / 历史版本'}`)), button(inConversation ? '返回对话' : '返回产物列表', close)), a.feedback,
      h('div', { className: 'gd-actions' }, !embedded && h('a', { href: d.url + '?versionId=' + encodeURIComponent(versionId), target: '_blank', rel: 'noopener' }, '独立预览'), d.artifact.publishedVersionId && (embedded ? button('查看已发布版本', () => a.run(() => load(d.artifact.publishedVersionId, false)), a.busy) : h('a', { href: d.url, target: '_blank', rel: 'noopener' }, '打开发布链接')),
        editable && button('继续 AI 编辑', () => a.run(() => start(d.version.solutionVersionId, inConversation ? `请继续编辑本对话中的「${d.version.spec.title}」，读取最新草稿后，先询问我需要怎样调整。` : `请读取并继续编辑产物 ${item.id}，当前草稿版本 ${d.artifact.draftVersionId}。先询问我需要怎样调整。`)), a.busy),
        editable && select(versionId, v => a.run(() => load(v)), versions.map(v => ({ id: v.id, name: `版本 ${v.version}${v.id === d.artifact.publishedVersionId ? ' · 已发布' : ''}` })), '产物版本'),
        editable && button('验证当前版本', () => a.run(() => api(path + '/validate', 'POST', { versionId }), '当前版本已通过配置和数据查询验证。'), a.busy),
        can('publish') && button(versionId === d.artifact.draftVersionId ? '发布此版本' : '回滚发布到此版本', () => release(versionId === d.artifact.draftVersionId ? 'publish' : 'rollback'), a.busy, 'gd-primary'),
        can('publish') && d.artifact.publishedVersionId && button('下架', () => release('unpublish'), a.busy),
        can('copy') && button('复制', () => a.run(async () => { await api(path + '/copy', 'POST', { versionId }); await refresh() }, '已创建副本。'), a.busy)),
      embedded ? h(EmbeddedPreview, { key: versionId + ':' + d.artifact.revision, url: d.url + '?versionId=' + encodeURIComponent(versionId) }) : h('iframe', { className: 'gd-preview', title: '大屏预览', key: versionId + ':' + d.artifact.revision, src: d.url + '?versionId=' + encodeURIComponent(versionId), allow: 'fullscreen' }),
      editable && h('section', { className: 'gd-card' }, h('h2', null, '编辑草稿'), h('p', null, '支持工业大屏模板和自由页面设计。可通过对话调整视觉、图表和布局；数据查询与统计口径保持版本管理。'),
        parsed && h('div', { className: 'gd-form' },
          h('div', { className: 'gd-columns' }, field('大屏标题', h(Input, { value: parsed.title ?? '', onChange: e => change(s => { s.title = e.target.value }) })), field('显示主题', select(parsed.theme?.preset ?? 'dark', v => change(s => { s.theme = { preset: v } }), [{ id: 'dark', name: '深色' }, { id: 'light', name: '浅色' }], '显示主题'))),
          field('页面呈现', select(parsed.presentation?.mode ?? 'classic', v => change(s => { if (v === 'classic') delete s.presentation; else s.presentation = { ...s.presentation, mode: v, width: s.presentation?.width ?? 1920, height: s.presentation?.height ?? 1080 } }), [{ id: 'classic', name: '基础组件' }, { id: 'industrial', name: '工业科技大屏' }, { id: 'code', name: '自由 HTML / CSS / JS' }], '页面呈现')),
          parsed.presentation?.mode === 'code' && h('div', { className: 'gd-form' }, ...['html', 'css', 'js'].map(k => field(k.toUpperCase(), h('textarea', { className: 'gd-json', value: parsed.presentation[k] ?? '', onChange: e => change(s => { s.presentation[k] = e.target.value }) })))),
          field('刷新间隔（秒）', h(Input, { type: 'number', min: 10, max: 3600, value: parsed.refresh?.intervalSeconds ?? 30, onChange: e => change(s => { s.refresh = { intervalSeconds: Number(e.target.value) } }) })),
          ...(parsed.widgets ?? []).map((w, index) => h('details', { key: w.id }, h('summary', null, '组件 · ' + (w.title ?? w.id)),
            field('组件标题 ' + (index + 1), h(Input, { value: w.title ?? '', onChange: e => change(s => { s.widgets[index].title = e.target.value }) })),
            h('div', { className: 'gd-columns' }, ...['x', 'y', 'w', 'h'].map(k => field(({ x: '横向位置', y: '纵向位置', w: '宽度', h: '高度' })[k] + ' ' + (index + 1), h(Input, { type: 'number', value: w.layout?.[k] ?? 0, onChange: e => change(s => { s.widgets[index].layout[k] = Number(e.target.value) }) }))))))),
        h('div', { className: 'gd-form' }, h('details', { open: !inConversation }, h('summary', null, '高级配置'), field('大屏配置', h('textarea', { className: 'gd-json', value: editor, onChange: e => setEditor(e.target.value) }))), button('保存为新草稿', save, a.busy || versionId !== d.artifact.draftVersionId, 'gd-primary')),
        h('details', null, h('summary', null, '数据集与统计口径'), h('pre', { style: { whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' } }, JSON.stringify(d.datasets, null, 2)))),
      can('share') && h('details', null, h('summary', null, '分享与协作权限'), h('p', null, '仅限当前租户成员或角色。格式：[{"subjectType":"role","subjectId":"角色ID","actions":["view"]}]。接收方仍需拥有相同方案和查询能力。'),
        h('div', { className: 'gd-form' }, field('分享列表 JSON', h('textarea', { value: grants, onChange: e => setGrants(e.target.value) })), button('保存分享范围', () => a.run(async () => { await api(path + '/share', 'POST', { expectedRevision: d.artifact.revision, grants: JSON.parse(grants) }); await load(versionId) }, '分享范围已更新。'), a.busy))),
      h('div', { className: 'gd-actions' }, ...[['archive', '归档', 'archived'], ['delete', '删除', 'deleted']].filter(([cap]) => can(cap)).map(([cap, label, state]) => button(label, () => a.run(async () => { if (!window.confirm(`确定${label}此产物？发布链接将不可访问。`)) return; await api(path + '/lifecycle', 'POST', { state, expectedRevision: d.artifact.revision }); await refresh(); close() }), a.busy))))
  }
  function ChatDashboards({ node, sessionId }) {
    const [selected, setSelected] = React.useState(null), [editing, setEditing] = React.useState(null), [prompt, setPrompt] = React.useState(''), a = useAction()
    const reply = async content => {
      if (!sessionId) throw Error('当前对话不可用，请重新打开会话。')
      await rpc('session/prompt', { request: { sessionId, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: content }] } })
    }
    return h('section', { className: 'gd-panel gd-chat', 'aria-label': '对话大屏' },
      !node.data.items.length && h('p', { className: 'gd-muted' }, '当前方案下没有匹配的大屏。可以继续描述需求，创建一个新大屏。'),
      ...node.data.items.map(item => h('article', { className: 'gd-card', key: item.id, 'aria-label': item.title },
        h('div', { className: 'gd-top' }, h('div', null, h('h2', null, item.title), h('small', null, 'AI 大屏 · 版本 ' + item.version)),
          h('div', { className: 'gd-actions' }, button('预览与操作', () => setSelected(item), false, 'gd-primary'), button('继续修改', () => { setEditing(item); setPrompt('') }, a.busy || !sessionId))),
        h('p', { className: 'gd-muted' }, '预览中可筛选、刷新和全屏查看；继续对话即可调整指标、图表和样式。'),
        editing?.id === item.id && h('form', { className: 'gd-form', onSubmit: e => {
          e.preventDefault(); void a.run(async () => {
            await reply(`请继续修改本对话中的「${item.title}」（上次展示为版本 ${item.version}）：\n${prompt.trim()}\n请读取最新草稿后修改并验证，完成后在当前对话展示大屏卡片。`)
            setEditing(null); setPrompt('')
          }, '修改要求已发送到当前对话。')
        } }, field('大屏修改要求', h('textarea', { required: true, maxLength: 8000, value: prompt, onChange: e => setPrompt(e.target.value), placeholder: '例如：改成浅色主题，增加按状态分组的工单数量。' })),
          h('div', { className: 'gd-actions' }, h(Button, { type: 'submit', variant: 'primary', disabled: a.busy || !prompt.trim() }, '发送到当前对话'), button('取消修改', () => setEditing(null), a.busy))))), a.feedback,
      selected && h(Modal, { open: true, title: '对话大屏预览与操作', closeLabel: '关闭大屏', className: 'gd-panel gd-chat-modal', contentClassName: 'gd-chat-modal-content', onClose: () => setSelected(null) },
        h(Artifact, { key: selected.id, item: { id: selected.id, draftVersionId: selected.versionId }, inConversation: true,
          close: () => setSelected(null), refresh: async () => {}, start: async (_solution, content) => { await reply(content); setSelected(null) } })))
  }
  function DashboardTurn({ turn, sessionId }) {
    const data = turn.data.get('gooci-dashboard')
    return data ? h(ChatDashboards, { node: { data }, sessionId }) : null
  }
  function Artifacts({ start, canCreate }) {
    const [items, setItems] = React.useState([]), [search, setSearch] = React.useState(''), [scope, setScope] = React.useState('all'), [state, setState] = React.useState('all'), [selected, setSelected] = React.useState(null), a = useAction()
    const reload = async () => setItems((await api('artifacts')).items)
    React.useEffect(() => { void a.run(reload) }, [])
    if (selected) return h(Artifact, { item: selected, close: () => setSelected(null), refresh: reload, start })
    return h(React.Fragment, null, h('div', { className: 'gd-top' }, h(Input, { 'aria-label': '搜索产物', placeholder: '搜索大屏名称', value: search, onChange: e => setSearch(e.target.value) }), select(scope, setScope, [{ id: 'all', name: '全部可见' }, { id: 'mine', name: '我创建的' }, { id: 'shared', name: '分享给我的' }], '产物归属'), select(state, setState, [{ id: 'all', name: '全部状态' }, { id: 'published', name: '已发布' }, { id: 'draft', name: '草稿' }, { id: 'archived', name: '已归档' }], '产物状态'), button('刷新产物', () => a.run(reload), a.busy)), a.feedback,
      !items.length && h('p', { className: 'gd-note' }, canCreate ? '还没有产物。新建对话并选择 AI 大屏方案，描述需求即可生成；大屏会同时保存在这里。' : '暂无可查看的大屏。获得授权并分享给你的大屏会显示在这里。'),
      h('div', { className: 'gd-artifacts' }, ...items.filter(i => i.title.toLowerCase().includes(search.toLowerCase()) && (scope === 'all' || (scope === 'mine' ? i.owned : !i.owned)) && (state === 'all' || (state === 'archived' ? i.lifecycle === 'archived' : i.lifecycle === 'active' && (state === 'published' ? i.publishedVersionId : !i.publishedVersionId)))).map(i => h('article', { className: 'gd-card', key: i.id }, h('h2', null, i.title), h('p', null, `${i.lifecycle === 'archived' ? '已归档' : i.publishedVersionId ? '已发布' : '草稿'} · ${i.owned ? '我创建的' : '分享给我的'}`), h('p', { className: 'gd-muted' }, new Date(i.updatedAt).toLocaleString()), button('查看大屏', () => setSelected(i), i.lifecycle !== 'active')))))
  }
  function Dashboard({ pageId, accessRevision, refreshAccess }) {
    const [boot, setBoot] = React.useState(null), [error, setError] = React.useState('')
    const reload = async () => { setBoot(await api('bootstrap')); await refreshAccess() }
    React.useEffect(() => {
      let active = true
      api('bootstrap').then(next => { if (active) { setBoot(next); setError('') } }).catch(e => { if (active) { setBoot(null); setError(e.message) } })
      return () => { active = false }
    }, [accessRevision])
    return h('div', { className: 'gd-panel' }, error && h('p', { role: 'alert', className: 'gd-error' }, error), !boot && !error && h('p', { role: 'status' }, '正在加载…'),
      boot && (pageId === 'sources' ? h(Sources, { boot, refreshBoot: reload }) : pageId === 'analysis' ? h(Analysis, { boot, start: actionsUI.start, resume: actionsUI.resume }) : pageId === 'artifacts' ? h(Artifacts, { key: accessRevision, start: actionsUI.start, canCreate: boot.solutions.some(s => s.available && boot.creationCapabilities.every(cap => s.capabilities.includes(cap))) }) : null))
  }
  let actionsUI
  return { inject: ['goociApps', 'layout', 'uiWorkspace', 'uiConversation', 'slots'], apply(ctx) {
    const resume = sessionId => { ctx.layout.selectPanel(null); ctx.uiWorkspace.openSession(sessionId) }
    const start = async (solutionVersionId, content) => {
      const workspace = (await rpc('workspace/initializeDefault', {})).workspace
      const { sessionId } = await rpc('session/create', { request: { workspaceId: workspace.workspaceId, agentPreset: 'gooci:' + solutionVersionId } })
      await rpc('session/prompt', { request: { sessionId, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: content }] } })
      resume(sessionId)
    }
    actionsUI = { start, resume, analysis: async id => { actionsUI.selectedSolution = id; await ctx.goociApps.open('dashboard', 'analysis') } }
    ctx.effect(() => ctx.goociApps.register('dashboard', { component: Dashboard }))
    ctx.uiConversation.events.register(dashboardNode)
    // Turn-tail delivery stays visible when the native tool process collapses.
    ctx.slots.inject('conversation.chat.turnTail', () => ctx.slots.register({ name: 'conversation.chat.turnTail', id: '@gooci/dsh-dashboard-plugin' }, DashboardTurn))
  } }
} })
