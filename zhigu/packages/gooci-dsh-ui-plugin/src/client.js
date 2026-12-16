// DSH's browser module format. Baseline modules are supplied by its shell.
window.__ModuleLoader__.load({
  id: '@gooci/dsh-ui-plugin',
  factory(require) {
    const React = require('react')
    const { Button, Input, Modal, Tooltip, SegmentedTabs, Pill, Tag, Menu, IconUserOutlineMedium, IconSettingsOutlineMedium,
      IconAgentPresetOutlineMedium, IconShieldOutlineMedium, IconLinkOutlineMedium, IconCodeOutlineMedium, IconDataOutlineMedium,
      IconPlayOutlineMedium, IconPauseOutlineMedium, IconEditOutlineMedium,
      IconSearchOutlineMedium, IconPlusOutlineMedium, IconRefreshOutlineMedium, IconChevronLeftOutlineMedium, IconChevronDownOutlineMedium } = require('@deepseek-ai/dsh-client-ui-primitives')
    const h = React.createElement
    const RBAC_PANEL = 'gooci-rbac'
    const MANAGEMENT_LABEL = '配置中心'
    // The platform owns its onboarding policy. Shadow only the upstream preview
    // notice, without acknowledging a version or depending on writable settings.
    function SkipPreviewNotice({ complete }) {
      React.useEffect(() => { complete() }, [complete])
      return null
    }
    function signedOut() {
      if (window.__GOOCI_EMBED__) { void window.__GOOCI_EMBED__.logout(); return }
      sessionStorage.clear(); localStorage.clear()
      localStorage.setItem('gooci-auth-change', String(Date.now()))
      location.replace('/login')
    }
    async function userApi(path, method = 'GET', body, signal) {
      const response = await fetch(path, { method, signal,
        ...(body === undefined ? {} : { headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }) })
      if (response.status === 401) { signedOut(); throw Error('请重新登录。') }
      const data = await response.json()
      if (!response.ok) throw Error(data.message || '请求失败，请重试。')
      if (method !== 'GET') window.dispatchEvent(new Event('gooci:access-changed'))
      return data
    }
    // The native Menu owns placement, keyboard navigation, focus return and theme.
    // A visually hidden input retains form submission and required-field validation.
    function DshSelect({ id, name, options, value, defaultValue, onChange, disabled = false, required = false, 'aria-label': ariaLabel, placeholder = '请选择' }) {
      const [selected, setSelected] = React.useState(() => defaultValue ?? options[0]?.id ?? '')
      const [open, setOpen] = React.useState(false), [invalid, setInvalid] = React.useState(false)
      const trigger = React.useRef(null)
      const close = React.useCallback(() => setOpen(false), [])
      const current = value ?? selected, option = options.find(item => item.id === current)
      const actual = option?.id ?? '', empty = !option || actual === ''
      React.useEffect(() => { if (disabled) setOpen(false) }, [disabled])
      const choose = next => {
        setOpen(false); setInvalid(false); setSelected(next)
        if (next !== actual) onChange?.({ target: { value: next }, currentTarget: { value: next } })
      }
      return h('span', { className: 'gooci-select-field' },
        h('input', { className: 'gooci-select-validity', name, value: actual, required, disabled, tabIndex: -1, 'aria-hidden': true,
          onChange: () => {}, onInvalid: event => { event.preventDefault(); setInvalid(true); trigger.current?.focus() } }),
        h(Menu, { className: 'gooci-select', listClassName: 'gooci-select-menu', open: open && !disabled, portal: true, autoFocus: true, onClose: close,
          selectedId: current, items: options.map(item => ({ id: item.id, label: item.name, disabled: Boolean(item.disabled) })), onSelect: choose,
          anchor: h(Button, { id, ref: trigger, type: 'button', variant: 'outline', className: 'gooci-select-trigger', disabled, 'aria-label': ariaLabel,
            'aria-haspopup': 'menu', 'aria-expanded': open && !disabled, 'aria-invalid': invalid || undefined, 'data-placeholder': empty,
            onClick: () => setOpen(previous => !previous), onKeyDown: event => { if (event.key === 'ArrowDown' || event.key === 'ArrowUp') { event.preventDefault(); setOpen(true) } } },
            h('span', { className: 'gooci-select-value', title: option?.name }, option?.name ?? placeholder), h(IconChevronDownOutlineMedium, { size: 16, 'aria-hidden': true })) }),
        invalid && h('small', { role: 'alert', className: 'gooci-users-error' }, '请选择一项。'))
    }
    function UserEditor({ editing, onClose, onSaved }) {
      const [busy, setBusy] = React.useState(false)
      const [error, setError] = React.useState('')
      const pending = React.useRef(false)
      const own = editing.kind === 'own', status = editing.kind === 'status'
      const title = status ? editing.user.accountDisabled ? '启用全局账号' : '停用全局账号' : own ? '修改我的密码' : '重置密码'
      const submit = async event => {
        event.preventDefault()
        if (pending.current || !event.currentTarget.reportValidity()) return
        const form = new FormData(event.currentTarget)
        pending.current = true; setBusy(true); setError('')
        try {
          const password = form.get('password')
          if (status) await userApi('/admin/api/users/' + editing.user.userId + '/disabled', 'POST', { disabled: !editing.user.accountDisabled })
          else if (own) {
            await userApi('/auth/password', 'POST', { currentPassword: form.get('currentPassword'), password })
            signedOut(); return
          } else await userApi('/admin/api/users/' + editing.user.userId + '/password', 'POST', { password })
          onSaved()
        } catch (failure) { setError(failure.message) }
        finally { pending.current = false; setBusy(false) }
      }
      return h(Modal, { open: true, title, closeLabel: '关闭', className: 'gooci-user-editor', onClose: () => { if (!pending.current) onClose() },
        description: status ? editing.user.accountDisabled ? `启用 ${editing.user.username} 的全局账号。已停用的租户成员关系仍保持停用。` : `停用 ${editing.user.username} 在所有租户中的登录，并撤销现有登录。租户成员关系和角色仍保留。` : own ? '密码适用于你的所有租户，修改后请使用新密码重新登录。' : `为 ${editing.user.username} 设置所有租户共用的新密码，并撤销现有登录。重置密码不会启用已停用的账号。` },
        h('form', { className: 'gooci-user-form', onSubmit: submit },
          own && h('div', { className: 'gooci-user-field' },
            h('label', { htmlFor: 'gooci-current-password' }, '当前密码'),
            h(Input, { id: 'gooci-current-password', name: 'currentPassword', type: 'password', autoComplete: 'current-password', required: true, minLength: 12, maxLength: 128, disabled: busy, 'data-modal-autofocus': true })),
          !status && h('div', { className: 'gooci-user-field' },
            h('label', { htmlFor: 'gooci-new-password' }, '新密码'),
            h(Input, { id: 'gooci-new-password', name: 'password', type: 'password', autoComplete: 'new-password', required: true, minLength: 12, maxLength: 128, disabled: busy, 'data-modal-autofocus': !own }),
            h('small', null, '密码至少 12 个字符')),
          error && h('p', { className: 'gooci-users-error', role: 'alert' }, error),
          h('div', { className: 'gooci-user-form-actions' },
            h(Button, { variant: 'ghost', disabled: busy, onClick: onClose }, '取消'),
            h(Button, { variant: 'primary', type: 'submit', disabled: busy }, busy ? '正在保存…' : status ? title : '保存'))))
    }
    const grantTypes = { preset: '预设', mcp: 'MCP', tool: '工具' }
    const dependencyIds = solution => [...new Set([solution.manifest.preset, ...solution.manifest.mcps, ...solution.manifest.tools])]
    const solutionOrigin = (solution, tenant, platform) => !solution.tenantId ? '平台方案' : solution.tenantId === tenant.tenant.tenantId ? '本租户方案' : platform.tenants.find(item => item.tenantId === solution.tenantId)?.name ?? '其他租户'
    const solutionScope = (solution, tenant, platform) => solutionOrigin(solution, tenant, platform) + (solution.tenantId && solution.tenantId !== tenant.tenant.tenantId ? ' · 以副本交付' : '')
    const resourceInTenant = (resource, resources, tenantId) => { const owner = resource.kind === 'tool' ? resources.find(row => row.id === resource.config.mcpId)?.tenantId : resource.tenantId; return !owner || owner === tenantId }
    function ResourceGrantPicker({ tenant, platform, value, onChange, busy }) {
      const [filter, setFilter] = React.useState('all'), [search, setSearch] = React.useState(''), [planId, setPlanId] = React.useState('')
      const resources = (platform?.resources ?? []).filter(item => resourceInTenant(item, platform.resources, tenant.tenant.tenantId)), solutions = (platform?.solutions ?? []).filter(item => !item.disabled)
      const query = search.trim().toLocaleLowerCase()
      const visible = resources.filter(item => (filter === 'all' || filter === item.kind) && (!query || `${item.name} ${item.id} ${item.description ?? ''}`.toLocaleLowerCase().includes(query)))
      const update = (ids, checked) => onChange(checked ? [...new Set([...value, ...ids])] : value.filter(id => !ids.includes(id)))
      const selectable = rows => rows.filter(item => !item.disabled).map(item => item.id)
      const plan = solutions.find(item => item.id === planId)
      const missing = plan ? dependencyIds(plan).filter(id => !resources.some(item => item.id === id && !item.disabled)) : []
      return h('div', { className: 'gooci-grant-picker' },
        h('div', { className: 'gooci-grant-helper' },
          h('label', { htmlFor: 'gooci-resource-plan' }, '按业务方案选择资源'),
          h('div', { className: 'gooci-grant-helper-row' },
            h(DshSelect, { id: 'gooci-resource-plan', value: planId, disabled: busy, onChange: event => setPlanId(event.target.value),
              options: [{ id: '', name: '请选择业务方案' }, ...solutions.map(item => ({ id: item.id, name: `${item.name} · v${item.version}（${solutionOrigin(item, tenant, platform)}）` }))] }),
            h(Button, { type: 'button', variant: 'outline', size: 'sm', disabled: busy || !plan || missing.length > 0, onClick: () => update(dependencyIds(plan), true) }, '勾选依赖资源')),
          h('p', { className: missing.length ? 'gooci-users-error' : 'gooci-users-muted' }, missing.length ? '此方案包含已停用或不存在的资源，请先处理。' : '按方案勾选所需资源；方案使用权限请通过「授予方案」交付。')),
        h('div', { className: 'gooci-grant-controls' },
          h('div', { className: 'gooci-grant-filters', 'aria-label': '授权资源类型' }, ...[{ id: 'all', name: '全部' }, ...Object.entries(grantTypes).map(([id, name]) => ({ id, name }))].map(item => h(Pill, { key: item.id, active: filter === item.id, disabled: busy, onClick: () => setFilter(item.id) }, item.name))),
          h(Input, { type: 'search', 'aria-label': '搜索授权资源', placeholder: '搜索名称、ID 或描述', value: search, onChange: event => setSearch(event.target.value) })),
        h('div', { className: 'gooci-grant-toolbar' }, h('span', { className: 'gooci-users-muted', role: 'status' }, `已选 ${value.length} 项资源`),
          h('div', { className: 'gooci-users-actions' },
            h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy || !selectable(visible).length, onClick: () => update(selectable(visible), true) }, filter === 'all' && !query ? '全选' : '全选当前结果'),
            h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy || !selectable(visible).length, onClick: () => update(selectable(visible), false) }, filter === 'all' && !query ? '取消全选' : '取消当前结果'))),
        h('div', { className: 'gooci-grant-groups' }, ...Object.entries(grantTypes).map(([kind, name]) => {
          const rows = visible.filter(item => item.kind === kind)
          return rows.length ? h('fieldset', { key: kind, className: 'gooci-grant-group' }, h('legend', null, name),
            h('div', { className: 'gooci-grant-toolbar' }, h('span', { className: 'gooci-users-muted' }, `${rows.filter(item => value.includes(item.id)).length} / ${rows.length}`),
              h('div', { className: 'gooci-users-actions' }, h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy, onClick: () => update(selectable(rows), true) }, '全选' + name),
                h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy, onClick: () => update(selectable(rows), false) }, '取消全选' + name))),
            ...rows.map(item => h('label', { key: item.id, className: 'gooci-grant-option' }, h('input', { type: 'checkbox', 'aria-label': `${name} · ${item.name}`, checked: value.includes(item.id), disabled: busy || item.disabled, onChange: event => update([item.id], event.target.checked) }),
              h('span', null, `${name} · ${item.name}`, item.description && h('small', { className: 'gooci-resource-option-description', title: item.description }, item.description), item.disabled && h('small', null, '已停用'))))) : null
        }), !visible.length && h('p', { className: 'gooci-users-muted' }, '没有匹配的资源')))
    }
    function SolutionResourcePicker({ resources, value, onChange, busy }) {
      const [tab, setTab] = React.useState('tools'), [queries, setQueries] = React.useState({ tools: '', mcps: '' })
      const tabs = [{ value: 'tools', kind: 'tool', name: '工具' }, { value: 'mcps', kind: 'mcp', name: 'MCP' }].map(item => ({ ...item,
        id: 'gooci-solution-' + item.value + '-tab', panelId: 'gooci-solution-' + item.value + '-panel', label: `${item.name}（${value[item.value].length}）` }))
      const update = (key, ids, checked) => onChange(current => ({ ...current,
        [key]: checked ? [...new Set([...current[key], ...ids])] : current[key].filter(id => !ids.includes(id)) }))
      return h('div', { className: 'gooci-solution-resources' },
        h(SegmentedTabs, { label: '方案工具与 MCP', items: tabs, value: tab, onChange: setTab }),
        ...tabs.map(item => {
          const rows = resources.filter(resource => resource.kind === item.kind), query = queries[item.value].trim().toLocaleLowerCase()
          const visible = rows.filter(resource => !query || [resource.name, resource.id, resource.description, resource.config?.toolName, resource.config?.rawName, resource.config?.serverName].filter(Boolean).join(' ').toLocaleLowerCase().includes(query))
          const selectable = visible.filter(resource => !resource.disabled).map(resource => resource.id)
          return h('div', { key: item.value, id: item.panelId, role: 'tabpanel', 'aria-labelledby': item.id, hidden: tab !== item.value,
            className: 'gooci-solution-resource-panel' }, tab === item.value && h(React.Fragment, null,
            h(Input, { type: 'search', 'aria-label': '搜索方案' + item.name, placeholder: '搜索名称、ID 或描述', value: queries[item.value], disabled: busy,
              onChange: event => setQueries(current => ({ ...current, [item.value]: event.target.value })) }),
            h('div', { className: 'gooci-grant-toolbar' },
              h('span', { className: 'gooci-users-muted', role: 'status' }, `已选 ${value[item.value].length} 项 · ${query ? '匹配' : '共'} ${visible.length} 项`),
              h('div', { className: 'gooci-users-actions' },
                h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy || !selectable.length, onClick: () => update(item.value, selectable, true) }, query ? '全选当前结果' : '全选'),
                h(Button, { type: 'button', variant: 'ghost', size: 'sm', disabled: busy || !visible.some(resource => value[item.value].includes(resource.id)), onClick: () => update(item.value, visible.map(resource => resource.id), false) }, query ? '取消当前结果' : '取消全选'))),
            h('div', { className: 'gooci-solution-resource-list' },
              ...visible.map(resource => h('label', { key: resource.id, className: 'gooci-grant-option' },
                h('input', { type: 'checkbox', 'aria-label': resource.name, checked: value[item.value].includes(resource.id), disabled: busy || resource.disabled && !value[item.value].includes(resource.id),
                  onChange: event => update(item.value, [resource.id], event.target.checked) }),
                h('span', null, resource.name, resource.description && h('small', { className: 'gooci-resource-option-description', title: resource.description }, resource.description), h('small', null, resource.id, resource.disabled ? ' · 已停用' : '')))),
              !visible.length && h('p', { className: 'gooci-users-muted' }, query ? `没有匹配的${item.name}` : `暂无可用${item.name}，请先登记或授予资源。`))))
        }),
        h('p', { className: 'gooci-users-muted' }, '工具清单限定方案可调用的工具；使用 MCP 工具时，还需在 MCP 页签勾选所属服务。'))
    }
    function SolutionDeliveryPicker({ tenant, platform, value, onChange, includeDependencies, setIncludeDependencies, busy }) {
      const solutions = platform?.solutions ?? [], resources = platform?.resources ?? []
      const selected = solutions.filter(item => value.includes(item.id))
      const required = [...new Set(selected.flatMap(dependencyIds))]
      const added = required.filter(id => !tenant.resources.some(item => item.id === id))
      const foreign = selected.some(item => item.tenantId && item.tenantId !== tenant.tenant.tenantId)
      return h('div', { className: 'gooci-solution-delivery' },
        h('fieldset', { className: 'gooci-rbac-checks gooci-delivery-options' }, h('legend', null, '交付给租户的方案版本'),
          ...solutions.map(item => {
            const unavailable = item.disabled || dependencyIds(item).some(id => !resources.some(resource => resource.id === id && !resource.disabled && resourceInTenant(resource, resources, tenant.tenant.tenantId)))
            return h('div', { key: item.id, className: 'gooci-delivery-option' },
              h('label', null, h('input', { type: 'checkbox', 'aria-label': `${item.name} · v${item.version}`, 'aria-describedby': 'gooci-solution-scope-' + item.id, checked: value.includes(item.id), disabled: busy || unavailable && !value.includes(item.id), onChange: event => onChange(event.target.checked ? [...value, item.id] : value.filter(id => id !== item.id)) }),
                h('span', null, `${item.name} · v${item.version}`, h('small', { id: 'gooci-solution-scope-' + item.id }, solutionScope(item, tenant, platform), unavailable ? ' · 依赖不可用或方案已停用' : ''))),
              h('details', null, h('summary', null, `查看 ${dependencyIds(item).length} 项依赖`), h('ul', null, ...dependencyIds(item).map(id => {
                const resource = resources.find(row => row.id === id)
                return h('li', { key: id }, `${grantTypes[resource?.kind] ?? '资源'} · ${resource?.name ?? id}${resource?.disabled ? '（已停用）' : ''}`)
              }))))
          }), !solutions.length && h('p', { className: 'gooci-users-muted' }, '暂无可交付方案，请先发布平台方案。')),
        h('label', { className: 'gooci-grant-option' }, h('input', { type: 'checkbox', checked: includeDependencies, disabled: busy, onChange: event => setIncludeDependencies(event.target.checked) }), '同时授予所需资源'),
        h('p', { className: includeDependencies || !added.length ? 'gooci-users-muted' : 'gooci-users-error', role: 'status' }, added.length ? includeDependencies ? `保存时将同时新增 ${added.length} 项依赖资源授权，已有资源授权保留。` : `还缺少 ${added.length} 项资源授权，请勾选「同时授予所需资源」或先授予资源。` : '所选方案依赖已授予租户。'),
        foreign && h('p', { className: 'gooci-users-muted' }, '来自其他租户的方案将以副本交付，原方案保持不变。MCP 凭证需在本租户的「MCP 连接」中单独配置。'))
    }
    function IntegrationPanel({ tenant, query }) {
      const [items, setItems] = React.useState([]), [editing, setEditing] = React.useState(null), [secret, setSecret] = React.useState(null)
      const [rotating, setRotating] = React.useState(null)
      const [busy, setBusy] = React.useState(false), [error, setError] = React.useState('')
      const tenantId = tenant.tenant.tenantId
      const load = async () => setItems((await userApi('/gooci/integrations?tenantId=' + encodeURIComponent(tenantId))).items)
      React.useEffect(() => { setSecret(null); setEditing(null); setRotating(null); setError(''); load().catch(e => setError(e.message)) }, [tenantId])
      const save = async (value, rotateSecret = false) => {
        setBusy(true); setError(''); setSecret(null)
        try {
          const { revision, ...input } = value
          const result = await userApi('/gooci/integrations', 'POST', { ...input, tenantId, rotateSecret })
          setSecret(result.clientSecret ? result : null); setEditing(null); setRotating(null); await load()
        } catch (e) { setError(e.message) } finally { setBusy(false) }
      }
      const reveal = async item => {
        setBusy(true); setError('')
        try { setSecret(await userApi('/gooci/integrations/secret', 'POST', { clientId: item.clientId })) }
        catch (e) { setError(e.message) } finally { setBusy(false) }
      }
      const newItem = () => setEditing({ create: true, clientId: '', name: '', identitySource: '', externalTenant: '', origins: [], defaultRoles: [tenantId + ':member'], solutions: [], autoProvision: true, disabled: false })
      const visible = items.filter(item => [item.name, item.clientId, item.externalTenant].some(value => value.includes(query)))
      const field = (name, label, extra = {}) => h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'integration-' + name }, label), h(Input, { id: 'integration-' + name, name, required: true, defaultValue: editing?.[name] ?? '', maxLength: 128, disabled: busy, ...extra }))
      return h('section', { className: 'gooci-rbac-section' },
        h('h3', null, '第三方接入'), h('p', { className: 'gooci-users-muted' }, '为第三方后端配置独立凭据。首次登录自动创建普通成员，业务权限由默认角色和允许方案共同决定。'),
        h(Button, { variant: 'primary', disabled: busy, onClick: newItem }, '新增接入应用'),
        error && !editing && !rotating && h('p', { role: 'alert', className: 'gooci-users-error' }, error),
        h('div', { className: 'gooci-users-table-wrap' }, h('table', { className: 'gooci-integration-table', 'aria-label': '接入应用列表' },
          h('colgroup', null, ...[19, 18, 10, 14, 10, 8, 21].map((width, index) => h('col', { key: index, style: { width: width + '%' } }))),
          h('thead', null, h('tr', null, ...['应用名称', 'Client ID', '第三方租户', '允许方案', '默认角色', '状态', '操作'].map(label => h('th', { key: label, scope: 'col' }, label)))),
          h('tbody', null, ...visible.map(item => h('tr', { key: item.clientId, 'aria-label': item.name },
            h('td', null, item.name, h('small', { className: 'gooci-users-muted', style: { display: 'block' } }, item.origins.join('、'))),
            h('td', null, h('code', null, item.clientId)), h('td', null, item.externalTenant),
            h('td', null, item.solutions.map(id => tenant.solutions.find(row => row.id === id)?.name ?? id).join('、') || '未授权方案，无法对话'),
            h('td', null, item.defaultRoles.map(id => tenant.roles.find(row => row.id === id)?.name ?? id).join('、') || '无'),
            h('td', null, item.disabled ? '已停用' : '已启用'),
            h('td', null, h('div', { className: 'gooci-users-actions' }, h(Button, { size: 'sm', disabled: busy, onClick: () => setEditing(item) }, '编辑接入'),
              h(Button, { size: 'sm', disabled: busy, onClick: () => reveal(item) }, '查看密钥'),
              h(Button, { size: 'sm', disabled: busy, onClick: () => setRotating(item) }, '更新密钥'),
              h(Button, { size: 'sm', disabled: busy, onClick: () => save({ ...item, disabled: !item.disabled }) }, item.disabled ? '启用接入' : '停用接入'))))),
          !visible.length && h('tr', null, h('td', { colSpan: 7 }, '暂无接入应用'))))),
        secret && h(Modal, { open: true, title: '接入密钥', closeLabel: '关闭', className: 'gooci-rbac-editor', onClose: () => setSecret(null) },
          h('p', { className: 'gooci-users-muted' }, '超级管理员可随时查看。请将密钥配置到第三方后端。'),
          h('p', null, 'Client ID：', h('code', null, secret.clientId)), h('p', { style: { overflowWrap: 'anywhere' } }, 'Client Secret：', h('code', null, secret.clientSecret)),
          h(Button, { variant: 'outline', onClick: () => setSecret(null) }, '关闭密钥')),
        rotating && h(Modal, { open: true, title: '更新接入密钥', closeLabel: '关闭', className: 'gooci-rbac-editor', onClose: () => { if (!busy) setRotating(null) } },
          error && h('p', { role: 'alert', className: 'gooci-users-error' }, error),
          h('p', null, `将为 ${rotating.name} 自动生成新密钥，旧密钥和已登录的嵌入会话立即失效。请同步更新第三方后端配置。`),
          h(Button, { variant: 'primary', disabled: busy, onClick: () => save(rotating, true) }, '生成新密钥')),
        editing && h(Modal, { open: true, title: editing.create ? '新增接入应用' : '编辑接入应用', closeLabel: '关闭', className: 'gooci-rbac-editor', onClose: () => { if (!busy) setEditing(null) } },
          error && h('p', { role: 'alert', className: 'gooci-users-error' }, error),
          h('form', { className: 'gooci-user-form', onSubmit: event => {
            event.preventDefault(); if (busy || !event.currentTarget.reportValidity()) return
            const form = new FormData(event.currentTarget)
            save({ ...editing, clientId: form.get('clientId'), name: form.get('name'), identitySource: form.get('identitySource'), externalTenant: form.get('externalTenant'), origins: String(form.get('origins')).split(/[\s,]+/).filter(Boolean), defaultRoles: form.getAll('defaultRoles'), solutions: form.getAll('solutions'), autoProvision: form.has('autoProvision') })
          } }, field('name', '应用名称'), field('clientId', 'Client ID', { readOnly: !editing.create, pattern: '[A-Za-z0-9][A-Za-z0-9_\\-]{0,127}', placeholder: '例如 aios-demo1' }),
          h('p', { className: 'gooci-users-muted' }, 'Client ID 全局唯一，支持字母、数字、下划线和连字符，创建后固定。'),
          field('identitySource', '身份源标识', { readOnly: !editing.create, placeholder: '例如 aios' }), field('externalTenant', '第三方租户标识', { readOnly: !editing.create, placeholder: '例如 ai-demo1' }),
          h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'integration-origins' }, '允许嵌入来源（每行一个）'), h('textarea', { id: 'integration-origins', name: 'origins', rows: 3, required: true, disabled: busy, defaultValue: editing.origins.join('\n'), placeholder: 'http://127.0.0.1:5555' })),
          h('fieldset', { className: 'gooci-rbac-checks' }, h('legend', null, '默认业务角色'), ...tenant.roles.filter(role => role.id !== tenantId + ':admin').map(role => h('label', { key: role.id }, h('input', { type: 'checkbox', name: 'defaultRoles', value: role.id, disabled: busy, defaultChecked: editing.defaultRoles.includes(role.id) }), role.name))),
          h('fieldset', { className: 'gooci-rbac-checks' }, h('legend', null, '允许使用的方案'), ...tenant.solutions.map(solution => h('label', { key: solution.id }, h('input', { type: 'checkbox', name: 'solutions', value: solution.id, disabled: busy, defaultChecked: editing.solutions.includes(solution.id) }), solution.name, ' · v', solution.version))),
          h('label', null, h('input', { type: 'checkbox', name: 'autoProvision', disabled: busy, defaultChecked: editing.autoProvision }), '允许首次登录自动注册'),
          h('div', { className: 'gooci-user-form-actions' }, h(Button, { type: 'button', disabled: busy, onClick: () => setEditing(null) }, '取消'), h(Button, { type: 'submit', variant: 'primary', disabled: busy }, busy ? '正在保存…' : '保存接入')))))
    }
    function McpEditor({ editing, tenant, onClose, onSaved }) {
      const row = editing.row ?? {}, scope = row.id ? (row.tenantId ? 'tenant' : 'platform') : editing.platformScope ? 'platform' : 'tenant'
      const [config, setConfig] = React.useState({ name: row.name ?? '', description: row.description ?? '', serverName: row.config?.serverName ?? '', url: row.config?.url ?? '', transport: row.config?.transport ?? 'streamable-http', userIdentity: Boolean(row.config?.userIdentity), headers: '' })
      const [importText, setImportText] = React.useState(''), [busy, setBusy] = React.useState(false), [error, setError] = React.useState(''), [result, setResult] = React.useState(null)
      const pending = React.useRef(false), formRef = React.useRef(null)
      const change = key => event => { setConfig(current => ({ ...current, [key]: event.target.value })); setResult(null) }
      const importConfig = event => {
        try {
          const source = JSON.parse(importText), entries = Object.entries(source.mcpServers ?? {})
          if (entries.length !== 1) throw new Error('请导入一个 MCP 服务的配置。')
          const [serverName, value] = entries[0]
          if (!value.url || value.disabled) throw new Error('请提供已启用的 HTTP 或 SSE MCP 配置。')
          setConfig(current => ({ ...current, name: current.name || serverName, serverName, url: value.url, transport: value.transport === 'sse' || /\/sse(?:[/?]|$)/i.test(value.url) ? 'sse' : 'streamable-http', headers: JSON.stringify(value.headers ?? {}, null, 2) }))
          event.currentTarget.closest('details').open = false
          setResult(null); setError('')
        } catch (failure) { setError(failure.message) }
      }
      const run = async save => {
        if (pending.current || !formRef.current.reportValidity()) return
        pending.current = true; setBusy(true); setError(''); setResult(null)
        try {
          const body = { name: config.name, description: config.description, serverName: config.serverName, url: config.url, transport: config.transport, userIdentity: config.userIdentity, scope,
            ...(row.id ? { id: row.id } : {}), ...(scope === 'tenant' ? { tenantId: row.tenantId ?? tenant?.tenant.tenantId } : {}) }
          if (config.headers.trim()) { try { body.headers = JSON.parse(config.headers) } catch { throw new Error('请求头需要是合法的 JSON 对象。') } }
          const response = await userApi('/gooci/rbac/commands/mcp.' + (save ? 'save' : 'test'), 'POST', body)
          if (save) onSaved(response); else setResult(response)
        } catch (failure) { setError(failure.message) }
        finally { pending.current = false; setBusy(false) }
      }
      const field = (key, label, props = {}) => h('div', { className: 'gooci-user-field', key }, h('label', { htmlFor: 'mcp-' + key }, label), h(Input, { id: 'mcp-' + key, value: config[key], onChange: change(key), required: true, disabled: busy, ...props }))
      return h(Modal, { open: true, title: row.id ? '管理 MCP 配置' : '新增 MCP', closeLabel: '关闭', className: 'gooci-rbac-editor gooci-rbac-editor--grants', onClose: () => { if (!pending.current) onClose() } },
        h('form', { ref: formRef, className: 'gooci-user-form', onSubmit: event => { event.preventDefault(); void run(true) } },
          h('p', { className: 'gooci-users-muted' }, scope === 'platform' ? '平台 MCP 可作为公共资源授予租户。' : '此配置及其工具仅用于当前租户。'),
          !row.id && h('details', { className: 'gooci-mcp-import' }, h('summary', null, '从 MCP JSON 导入'),
            h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'mcp-import' }, 'MCP 配置 JSON'), h('textarea', { id: 'mcp-import', rows: 5, value: importText, disabled: busy, onChange: event => setImportText(event.target.value) })),
            h(Button, { type: 'button', size: 'sm', variant: 'outline', disabled: busy, onClick: importConfig }, '填入配置')),
          field('name', '名称', { maxLength: 128 }), field('serverName', 'MCP 命名空间', { pattern: '[A-Za-z0-9_-]{1,32}', readOnly: Boolean(row.id) }),
          h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'mcp-description' }, '资源描述'), h('textarea', { id: 'mcp-description', rows: 3, maxLength: 4000, value: config.description, disabled: busy, onChange: change('description'), placeholder: '说明此 MCP 提供的业务能力。' })),
          h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'mcp-transport' }, '传输类型'), h(DshSelect, { id: 'mcp-transport', value: config.transport, disabled: busy, onChange: change('transport'), options: [{ id: 'streamable-http', name: 'HTTP / RPC' }, { id: 'sse', name: 'SSE' }] })),
          field('url', 'MCP 服务地址', { type: 'url', maxLength: 2048 }),
          h('label', null, h('input', { type: 'checkbox', checked: config.userIdentity, disabled: busy, onChange: event => setConfig(value => ({ ...value, userIdentity: event.target.checked })) }), '传递已验证的第三方用户身份'),
          config.userIdentity && h('p', { className: 'gooci-users-muted' }, '使用此连接的会话须从 AIOS 等第三方系统免登进入。直接用 DSH 账号密码登录无法提供第三方用户身份，相关方案将不可用。测试连接和发现工具使用已保存的请求头，连接测试成功不代表本地登录用户可用。'),
          h('fieldset', { className: 'gooci-mcp-auth' }, h('legend', null, '认证与请求头'),
            h('p', { className: 'gooci-users-muted', role: 'status' }, row.hasHeaders ? `已配置自定义请求头${row.headerNames?.length ? '：' + row.headerNames.join('、') : ''}；内容已加密，不回显。` : '尚未配置请求头。如服务需要认证，请填写服务要求的请求头。'),
            h('div', { className: 'gooci-user-field' }, h('label', { htmlFor: 'mcp-headers' }, '请求头 JSON'), h('textarea', { id: 'mcp-headers', rows: 4, value: config.headers, disabled: busy, placeholder: row.hasHeaders ? '已加密保存，留空保留；填 {} 清除' : '{"X-Enterprise-Id":"SYSTEM"}', onChange: change('headers'), maxLength: 16384 })),
            h('small', null, '支持 Authorization（如 Bearer Token）、X-API-Key 或服务约定的自定义请求头。空白不会清除已保存的配置。')),
          h('p', { className: 'gooci-users-muted' }, '请求头加密保存且不回显。保存时自动测试连接并发现工具；方案中需勾选 MCP 和允许使用的工具，再授予业务角色。'),
          result && h('div', { role: 'status', className: 'gooci-mcp-result' }, h('strong', null, `连接成功 · ${result.tools.length} 个工具`), h('ul', null, ...result.tools.map(tool => h('li', { key: tool.name }, tool.name, tool.description && h('small', null, tool.description))))),
          error && h('p', { role: 'alert', className: 'gooci-users-error' }, error),
          h('div', { className: 'gooci-user-form-actions' }, h(Button, { type: 'button', variant: 'ghost', disabled: busy, onClick: onClose }, '取消'), h(Button, { type: 'button', variant: 'outline', disabled: busy, onClick: () => run(false) }, '测试连接'), h(Button, { type: 'submit', variant: 'primary', disabled: busy }, busy ? '正在连接…' : '保存并发现工具'))))
    }
    function RbacEditor({ editing, tenant, platform, onClose, onSaved }) {
      const [busy, setBusy] = React.useState(false), [error, setError] = React.useState('')
      const [resourceKind, setResourceKind] = React.useState('preset')
      const [grantResources, setGrantResources] = React.useState(() => (tenant?.resources ?? []).filter(item => !item.disabled).map(item => item.id))
      const [grantSolutions, setGrantSolutions] = React.useState(() => (tenant?.solutions ?? []).map(item => item.id))
      const [includeDependencies, setIncludeDependencies] = React.useState(true)
      const [solutionResources, setSolutionResources] = React.useState(() => ({ tools: editing.row?.manifest?.tools ?? [], mcps: editing.row?.manifest?.mcps ?? [] }))
      const pending = React.useRef(false)
      const row = editing.row ?? {}
      const titles = { 'tenant.create': '创建租户', 'member.create': '创建租户成员', 'member.add': '添加已有账号', 'member.update': '分配成员角色',
        'role.create': '创建业务角色', 'role.permissions': '角色方案授权', 'tenant.grants': '租户资源授权', 'tenant.solutions': '租户方案授权',
        'resource.put': '登记平台资源', 'resource.describe': '编辑资源描述', 'solution.publish': '发布方案版本', 'binding.put': '配置 MCP 凭证' }
      const field = (name, label, props = {}) => h('div', { className: 'gooci-user-field', key: name },
        h('label', { htmlFor: 'rbac-' + name }, label), h(Input, { id: 'rbac-' + name, name, required: true, disabled: busy, maxLength: 128, ...props }))
      const choice = (name, label, options, props = {}) => h('div', { className: 'gooci-user-field', key: name },
        h('label', { htmlFor: 'rbac-' + name }, label), h(DshSelect, { id: 'rbac-' + name, name, disabled: busy, required: true, options, ...props }))
      const checks = (name, label, options, checked = [], emptyText = '暂无可分配项，请先完成上级授权。') => h('fieldset', { className: 'gooci-rbac-checks', key: name }, h('legend', null, label),
        ...options.map(item => h('label', { key: item.id }, h('input', { type: 'checkbox', name, value: item.id, defaultChecked: checked.includes(item.id), disabled: busy || item.disabled }), item.name)),
        !options.length && h('p', { className: 'gooci-users-muted' }, emptyText))
      const inputs = []
      const kind = editing.kind
      if (['tenant.create', 'role.create', 'resource.put'].includes(kind)) inputs.push(field('name', '名称', { defaultValue: row.name ?? '' }))
      if (kind === 'member.add') inputs.push(choice('sourceTenantId', '账号来源租户', [{ id: '', name: '请选择账号所在租户' }, ...(platform?.tenants ?? []).map(item => ({ id: item.tenantId, name: item.name }))]))
      if (kind === 'member.create' || kind === 'member.add') inputs.push(field('username', '账号', { minLength: 3, maxLength: 64, autoComplete: 'off' }))
      if (kind === 'member.create') inputs.push(field('password', '初始密码', { type: 'password', minLength: 12, autoComplete: 'new-password' }))
      if (['member.create', 'member.add', 'member.update'].includes(kind)) inputs.push(checks('roles', '成员角色', tenant?.roles ?? [], row.roles ?? [tenant?.tenant.tenantId + ':member']))
      if (kind === 'role.permissions') {
        inputs.push(checks('solutions', '允许使用的方案版本', (tenant?.solutions ?? []).map(item => ({ ...item, name: `${item.name} · v${item.version}` })), row.solutions, '本租户尚未获授方案。请先到「租户方案」授予或发布方案，再为角色授权。'))
        inputs.push(h('p', { key: 'solution-access-hint', className: 'gooci-users-muted' }, 'AI 大屏还需在「应用 → AI 大屏 → 数据源中心」绑定数据源并授予角色分析能力。通过第三方免登使用时，还需在「第三方接入」中允许该方案版本。'))
      }
      if (kind === 'tenant.grants') inputs.push(h(ResourceGrantPicker, { key: 'grant-resources', tenant, platform, value: grantResources, onChange: setGrantResources, busy }))
      if (kind === 'tenant.solutions') inputs.push(h(SolutionDeliveryPicker, { key: 'grant-solutions', tenant, platform, value: grantSolutions, onChange: setGrantSolutions, includeDependencies, setIncludeDependencies, busy }))
      if (kind === 'resource.put') {
        inputs.push(field('id', '资源 ID', { placeholder: '例如 mcp:erp' }))
        inputs.push(choice('kind', '资源类型', [{ id: 'preset', name: '预设' }, { id: 'mcp', name: 'MCP' }, { id: 'tool', name: '工具' }], { value: resourceKind, onChange: event => setResourceKind(event.target.value) }))
        if (resourceKind === 'preset') inputs.push(field('presetId', '已部署的 DSH 预设 ID', { placeholder: '例如 standard 或 minimal' }))
        if (resourceKind === 'mcp') inputs.push(field('serverName', 'MCP 命名空间', { pattern: '[A-Za-z0-9_-]{1,32}' }), field('url', 'MCP 服务地址', { type: 'url', maxLength: 2048 }),
          h('label', null, h('input', { type: 'checkbox', checked: config.userIdentity, disabled: busy, onChange: event => setConfig(value => ({ ...value, userIdentity: event.target.checked })) }), '传递已验证的第三方用户身份'),
          config.userIdentity && h('p', { className: 'gooci-users-muted' }, '运行时使用面向此 MCP 的短期签名令牌，仅供已验证的外部用户使用。发现工具使用上方连接配置。'), checks('credentialRequired', '连接要求', [{ id: 'yes', name: '需要租户提供凭证' }], ['yes']))
        if (resourceKind === 'tool') inputs.push(field('toolName', '工具调用名', { placeholder: '例如 mcp__erp__query_orders' }),
          choice('mcpId', '所属 MCP', [{ id: '', name: '本地工具' }, ...(platform?.resources ?? []).filter(item => item.kind === 'mcp')], { required: false }), field('rawName', 'MCP 远端工具名', { required: false, placeholder: '本地工具无需填写' }))
      }
      if (kind === 'resource.describe') inputs.push(h('p', { key: 'resource-name', className: 'gooci-users-muted gooci-resource-editor-summary' }, row.name, ' · ', row.id))
      if (['resource.put', 'resource.describe'].includes(kind)) inputs.push(h('div', { className: 'gooci-user-field', key: 'description' },
        h('label', { htmlFor: 'rbac-description' }, '资源描述'), h('textarea', { id: 'rbac-description', name: 'description', rows: 4, maxLength: 4000, disabled: busy, defaultValue: row.description ?? '', placeholder: '说明资源能做什么，以及适用的业务场景。' })))
      if (kind === 'solution.publish') {
        const resources = platform && editing.platformScope ? platform.resources : tenant?.resources ?? []
        inputs.push(h('div', { key: 'solution-details', className: 'gooci-solution-details' }, field('name', '名称', { defaultValue: row.name ?? '' }),
          choice('preset', '业务预设', resources.filter(item => item.kind === 'preset' && !item.disabled), { defaultValue: row.manifest?.preset })))
        inputs.push(h('p', { key: 'analytics-hint', className: 'gooci-users-muted' }, row.manifest?.analytics ? '此方案已绑定 AI 大屏数据源。发布新版本会保留分析绑定；所需 MCP 和工具不可移除。更换数据源请到「应用 → AI 大屏」。' : '如需 AI 大屏，请先保存，再到「应用 → AI 大屏 → 数据源中心」绑定此方案。仅修改方案名称不会启用分析能力。'))
        inputs.push(h('p', { key: 'preset-hint', className: 'gooci-users-muted gooci-solution-preset-hint' }, '业务预设提供基础指令和插件配置，发布时保存为版本快照。可调用的工具及 MCP 在下方单独选择。'))
        inputs.push(h(SolutionResourcePicker, { key: 'solution-resources', resources, value: solutionResources, onChange: setSolutionResources, busy }))
        inputs.push(h('div', { className: 'gooci-user-field', key: 'instructions' }, h('label', { htmlFor: 'rbac-instructions' }, '业务指令'),
          h('textarea', { id: 'rbac-instructions', name: 'instructions', rows: 3, maxLength: 16000, disabled: busy, defaultValue: row.manifest?.instructions ?? '' })))
      }
      if (kind === 'binding.put') inputs.push(h('div', { className: 'gooci-user-field', key: 'headers' }, h('label', { htmlFor: 'rbac-headers' }, '租户请求头 JSON'), h('textarea', { id: 'rbac-headers', name: 'headers', rows: 4, maxLength: 16384, disabled: busy, placeholder: '留空保留；填 {} 使用空请求头' })), field('credential', '新凭证', { type: 'password', maxLength: 8192, autoComplete: 'new-password', required: false }), h('p', { className: 'gooci-users-muted', key: 'hint' }, '请求头与凭证加密保存，不回显。租户请求头替换平台默认请求头；留空保留。新凭证留空保存会移除已有 Bearer 凭证。'))
      const submit = async event => {
        event.preventDefault(); if (pending.current || !event.currentTarget.reportValidity()) return
        const form = new FormData(event.currentTarget); const body = {}
        if (!['tenant.create', 'resource.put', 'resource.describe'].includes(kind)) body.tenantId = tenant?.tenant.tenantId
        for (const key of ['name', 'username', 'password', 'sourceTenantId', 'preset', 'instructions', 'description']) if (form.has(key)) body[key] = form.get(key)
        for (const key of ['roles', 'resources', 'solutions', 'tools', 'mcps']) if (inputs.some(input => input.key === key)) body[key] = form.getAll(key)
        if (kind === 'tenant.grants') body.resources = grantResources
        if (kind === 'tenant.solutions') {
          body.solutions = grantSolutions; body.includeDependencies = includeDependencies
          body.copyTenantSolutions = grantSolutions.some(id => { const item = platform.solutions.find(item => item.id === id); return item?.tenantId && item.tenantId !== tenant.tenant.tenantId })
        }
        if (kind === 'member.update') body.userId = row.userId
        if (kind === 'resource.describe') body.id = row.id
        if (kind === 'role.permissions') body.roleId = row.id
        if (kind === 'binding.put') { body.resourceId = row.id; body.credential = form.get('credential'); if (form.get('headers')?.trim()) { try { body.headers = JSON.parse(form.get('headers')) } catch { setError('请求头需要是合法的 JSON 对象。'); return } } }
        if (kind === 'resource.put') {
          body.id = form.get('id'); body.kind = resourceKind
          body.config = resourceKind === 'preset' ? { presetId: form.get('presetId') } : resourceKind === 'mcp' ? { serverName: form.get('serverName'), url: form.get('url'), credentialRequired: form.getAll('credentialRequired').includes('yes') } :
            { toolName: form.get('toolName'), ...(form.get('mcpId') ? { mcpId: form.get('mcpId'), rawName: form.get('rawName') } : {}) }
        }
        if (kind === 'solution.publish') {
          body.tools = solutionResources.tools; body.mcps = solutionResources.mcps
          body.scope = editing.platformScope ? 'platform' : 'tenant'; if (row.solutionId && (editing.platformScope || row.tenantId === tenant?.tenant.tenantId)) body.solutionId = row.solutionId
        }
        pending.current = true; setBusy(true); setError('')
        try { const result = await userApi('/gooci/rbac/commands/' + kind, 'POST', body); onSaved(result) }
        catch (failure) { setError(failure.message) }
        finally { pending.current = false; setBusy(false) }
      }
      const invalidDelivery = kind === 'tenant.solutions' && grantSolutions.some(id => {
        const item = platform.solutions.find(row => row.id === id)
        return !item || item.disabled || dependencyIds(item).some(resourceId => !platform.resources.some(resource => resource.id === resourceId && !resource.disabled && resourceInTenant(resource, platform.resources, tenant.tenant.tenantId)) || !includeDependencies && !tenant.resources.some(resource => resource.id === resourceId))
      })
      return h(Modal, { open: true, title: titles[kind], closeLabel: '关闭', className: 'gooci-rbac-editor' + (['tenant.grants', 'tenant.solutions'].includes(kind) ? ' gooci-rbac-editor--grants' : kind === 'solution.publish' ? ' gooci-rbac-editor--solution' : ''), onClose: () => { if (!pending.current) onClose() } },
        h('form', { className: 'gooci-user-form', onSubmit: submit }, ...inputs,
          error && h('p', { className: 'gooci-users-error', role: 'alert' }, error),
          h('div', { className: 'gooci-user-form-actions' }, h(Button, { variant: 'ghost', disabled: busy, onClick: onClose }, '取消'), h(Button, { variant: 'primary', type: 'submit', disabled: busy || invalidDelivery }, busy ? '正在保存…' : '保存'))))
    }
    function RbacPanel({ back }) {
      const user = usePrincipal()
      const [tab, setTab] = React.useState('solutions'), [queries, setQueries] = React.useState({})
      const [tenantTab, setTenantTab] = React.useState('solutions')
      const [resourceKind, setResourceKind] = React.useState('all')
      const [platform, setPlatform] = React.useState(null), [tenant, setTenant] = React.useState(null), [selectedTenant, setSelectedTenant] = React.useState('')
      const [tenants, setTenants] = React.useState([]), [solutions, setSolutions] = React.useState([]), [audit, setAudit] = React.useState([])
      const [error, setError] = React.useState(''), [pendingAction, setPendingAction] = React.useState(false), [loading, setLoading] = React.useState(true), [editing, setEditing] = React.useState(null), [accountEditing, setAccountEditing] = React.useState(null)
      const pending = React.useRef(false)
      const loadSerial = React.useRef(0)
      const isPlatform = user?.role === 'superadmin', canManage = isPlatform || user?.tenantAdmin
      const busy = pendingAction || loading
      const tenantId = selectedTenant || user?.tenantId
      const tenantDetails = canManage && tab === 'tenants' && (!isPlatform || Boolean(selectedTenant))
      const queryKey = tenantDetails ? `tenant:${tenantId}:${tenantTab}` : tab
      const tenantReady = Boolean(tenant && tenant.tenant.tenantId === tenantId)
      // Opening a tenant card reloads details even for the current work tenant.
      const load = React.useCallback(async signal => {
        if (!user) return
        const serial = ++loadSerial.current
        setLoading(true); setError('')
        try {
          const [available, memberships, catalog, tenantData, history] = await Promise.all([
            userApi('/gooci/rbac/solutions', 'GET', undefined, signal), userApi('/auth/tenants', 'GET', undefined, signal),
            isPlatform ? userApi('/gooci/rbac/platform', 'GET', undefined, signal) : null,
            canManage ? userApi('/gooci/rbac/tenant?tenantId=' + encodeURIComponent(tenantId), 'GET', undefined, signal) : null,
            canManage ? userApi('/gooci/rbac/audit?tenantId=' + encodeURIComponent(tenantId), 'GET', undefined, signal) : [],
          ])
          if (signal?.aborted || serial !== loadSerial.current) return
          setSolutions(available.items); setTenants(memberships.items); setPlatform(catalog); setTenant(tenantData); setAudit(history); setError('')
        } catch (failure) {
          if (!signal?.aborted && serial === loadSerial.current) throw failure
        } finally { if (!signal?.aborted && serial === loadSerial.current) setLoading(false) }
      }, [user, isPlatform, canManage, tenantId, selectedTenant])
      React.useEffect(() => { const control = new AbortController(); load(control.signal).catch(failure => { if (!control.signal.aborted) setError(failure.message) }); return () => control.abort() }, [load])
      const action = async (command, body) => {
        if (pending.current) return
        pending.current = true; setPendingAction(true); setError('')
        try { await userApi('/gooci/rbac/commands/' + command, 'POST', body); await load() }
        catch (failure) { setError(failure.message) }
        finally { pending.current = false; setPendingAction(false) }
      }
      const switchTenant = async event => {
        setPendingAction(true)
        try { await userApi('/auth/tenant', 'POST', { tenantId: event.target.value }); sessionStorage.clear(); localStorage.clear(); localStorage.setItem('gooci-auth-change', String(Date.now())); location.replace('/') }
        catch (failure) { setError(failure.message); setPendingAction(false) }
      }
      const button = (label, kind, row, extras = {}) => h(Button, { variant: 'outline', size: 'sm', disabled: busy, onClick: () => setEditing({ kind, row, ...extras }) }, label)
      const table = (label, headings, rows) => h('div', { className: 'gooci-users-table-wrap' }, h('table', { 'aria-label': label },
        h('thead', null, h('tr', null, ...headings.map(text => h('th', { key: text, scope: 'col' }, text)))), h('tbody', null, ...rows,
          !rows.length && h('tr', null, h('td', { colSpan: headings.length, className: 'gooci-users-empty' }, (queries[queryKey] ?? '').trim() ? '没有匹配的记录' : '暂无记录')))))
      const section = (title, controls, content) => h('section', { className: 'gooci-rbac-section', 'aria-label': title },
        h('div', { className: 'gooci-users-toolbar' }, h('h2', null, title), h('div', { className: 'gooci-users-actions' }, ...controls)), content)
      const tabs = [
        { value: 'solutions', text: '业务方案', icon: IconAgentPresetOutlineMedium },
        ...(canManage ? [{ value: 'tenants', text: '租户管理', icon: IconShieldOutlineMedium }] : []),
        ...(isPlatform ? [{ value: 'resources', text: '资源管理', icon: IconLinkOutlineMedium }] : []),
      ].map(item => ({ ...item, id: 'gooci-tab-' + item.value, panelId: 'gooci-panel-' + item.value,
        label: h(React.Fragment, null, h(item.icon, { size: 18 }), item.text) }))
      const query = (queries[queryKey] ?? '').trim().toLocaleLowerCase()
      const matches = (...values) => !query || values.some(value => String(value ?? '').toLocaleLowerCase().includes(query))
      const memberRoleLabel = item => item.accountProtected ? '超级管理员' : item.roles.map(id => tenant.roles.find(role => role.id === id)?.name).filter(Boolean).join('、') || '未分配'
      const primary = (label, kind, extras = {}) => h(Button, { variant: 'primary', disabled: busy || (kind === 'solution.publish' && !isPlatform && !tenantReady), onClick: () => setEditing({ kind, ...extras }) }, h(IconPlusOutlineMedium, { size: 16 }), label)
      const empty = (text, searching = false) => h('div', { className: 'gooci-management-empty', role: 'status' },
        h(IconSearchOutlineMedium, { size: 24 }), h('p', null, searching ? '没有找到匹配的内容' : text))
      const summary = (title, text) => h('div', { className: 'gooci-management-summary' }, h('h2', null, title), h('span', { className: 'gooci-users-muted', 'aria-live': 'polite' }, text))
      const resourceTypes = grantTypes
      const resourceIcons = { preset: IconAgentPresetOutlineMedium, mcp: IconLinkOutlineMedium, tool: IconCodeOutlineMedium }
      const filteredSolutions = solutions.filter(item => matches(item.name))
      const filteredTenants = (platform?.tenants ?? []).filter(item => matches(item.name))
      const filteredResources = (platform?.resources ?? []).filter(item => (resourceKind === 'all' || item.kind === resourceKind) && matches(item.name, item.id, item.description, resourceTypes[item.kind]))
      const tenantTabs = [
        { value: 'solutions', label: '租户方案', search: '搜索租户方案' },
        { value: 'roles', label: '业务角色', search: '搜索业务角色' },
        { value: 'members', label: '租户成员', search: '搜索租户成员' },
        { value: 'connections', label: 'MCP 连接', search: '搜索 MCP 连接' },
        ...(isPlatform ? [{ value: 'integrations', label: '第三方接入', search: '搜索接入应用' }] : []),
        { value: 'audit', label: '审计记录', search: '搜索审计记录' },
      ].map(item => ({ ...item, id: 'gooci-tenant-tab-' + item.value, panelId: 'gooci-tenant-panel-' + item.value }))
      const searchLabel = tab === 'solutions' ? '搜索业务方案' : tab === 'resources' ? '搜索资源' : tenantDetails ? tenantTabs.find(item => item.value === tenantTab).search : '搜索租户'
      const search = h(Input, { className: 'gooci-management-search', icon: h(IconSearchOutlineMedium, { size: 16 }), type: 'search',
        'aria-label': searchLabel, placeholder: searchLabel, value: queries[queryKey] ?? '', onChange: event => setQueries(current => ({ ...current, [queryKey]: event.target.value })) })
      const controls = tab === 'resources' ? [primary('新增 MCP', 'mcp.save', { platformScope: true }), primary('登记资源', 'resource.put')] : tab === 'tenants' && isPlatform ? [primary('创建租户', 'tenant.create')] :
        tab === 'solutions' && canManage ? [primary(isPlatform ? '发布平台方案' : '发布租户方案', 'solution.publish', { platformScope: isPlatform })] : []
      const manageTenant = id => {
        setTenant(null); setLoading(true); setSelectedTenant(id); setTenantTab('solutions')
        setQueries(current => Object.fromEntries(Object.entries(current).filter(([key]) => key !== 'tenants' && !key.startsWith('tenant:'))))
      }
      const selectSolution = async item => {
        if (pending.current) return
        pending.current = true; setPendingAction(true); setError('')
        try {
          // DSH's native new-session preset selector consumes this authorized roster.
          await userApi('/gooci/rbac/selection', 'POST', { versionId: item.id })
          back(); location.reload()
        } catch (failure) { setError(failure.message) }
        finally { pending.current = false; setPendingAction(false) }
      }
      let tenantContent
      if (tenantReady && tenantDetails) {
        if (tenantTab === 'members') tenantContent = section('租户成员', [button('创建成员', 'member.create'), ...(isPlatform ? [button('添加已有账号', 'member.add')] : [])], h(React.Fragment, null,
          h('p', { className: 'gooci-member-scope gooci-users-muted' }, isPlatform ? '成员启停只影响本租户；全局账号启停和密码重置影响该账号的所有租户。' : '成员启停只影响本租户；全局账号和密码由平台管理员维护。'),
          table('租户成员列表', ['账号', '角色', '成员状态', '全局账号状态', '操作'], tenant.members.filter(item => matches(item.username, memberRoleLabel(item))).map(item => h('tr', { key: item.userId },
            h('td', null, item.username),
            h('td', null, memberRoleLabel(item)),
            h('td', null, h('span', { className: 'gooci-users-status', 'data-disabled': item.disabled }, item.disabled ? '本租户已停用' : '正常')),
            h('td', null, h('span', { className: 'gooci-users-status', 'data-disabled': item.accountDisabled }, item.accountDisabled ? '全局已停用' : '正常')),
            h('td', null, item.accountProtected ? h('span', { className: 'gooci-users-muted' }, '平台管理员受保护') : h('div', { className: 'gooci-users-actions gooci-member-actions' },
              button('分配角色', 'member.update', item),
              h(Button, { size: 'sm', variant: 'outline', disabled: busy, 'aria-label': `${item.disabled ? '启用' : '停用'}成员 ${item.username}`, onClick: () => action('member.update', { tenantId, userId: item.userId, disabled: !item.disabled }) }, item.disabled ? '启用成员' : '停用成员'),
              isPlatform && h(Button, { size: 'sm', variant: 'outline', disabled: busy, 'aria-label': `重置 ${item.username} 的密码`, onClick: () => setAccountEditing({ kind: 'reset', user: item }) }, '重置密码'),
              isPlatform && h(Button, { size: 'sm', variant: 'outline', disabled: busy, 'aria-label': `${item.accountDisabled ? '启用' : '停用'}全局账号 ${item.username}`, onClick: () => setAccountEditing({ kind: 'status', user: item }) }, item.accountDisabled ? '启用全局账号' : '停用全局账号'))))))))
        if (tenantTab === 'roles') tenantContent = section('业务角色', [button('创建角色', 'role.create')], table('业务角色列表', ['角色', '已授权方案', '操作'], tenant.roles.filter(item => matches(item.name, ...item.solutions.map(id => tenant.solutions.find(solution => solution.id === id)?.name))).map(item => h('tr', { key: item.id }, h('td', null, item.name), h('td', null, item.solutions.map(id => tenant.solutions.find(solution => solution.id === id)?.name).filter(Boolean).join('、') || '无'), h('td', null, button('方案授权', 'role.permissions', item))))))
        if (tenantTab === 'solutions') tenantContent = section('租户方案', [...(isPlatform ? [button('授予方案', 'tenant.solutions'), button('授予资源', 'tenant.grants')] : []), button('发布租户方案', 'solution.publish')], table('租户方案列表', ['方案', '版本', '类型', '状态', '操作'], tenant.solutions.filter(item => matches(item.name)).map(item => h('tr', { key: item.id }, h('td', null, item.name), h('td', null, item.version), h('td', null, item.manifest?.analytics ? 'AI 大屏' : '普通对话'), h('td', null, item.disabled ? '已停用' : '已发布'), h('td', null, h('div', { className: 'gooci-users-actions' }, button(item.tenantId || isPlatform ? '发布新版本' : '基于此方案发布', 'solution.publish', item, { platformScope: isPlatform && !item.tenantId }),
            (isPlatform || item.tenantId === tenantId) && h(Button, { size: 'sm', variant: 'ghost', disabled: busy, onClick: () => action('solution.status', { tenantId, id: item.id, disabled: !item.disabled }) }, item.disabled ? '启用方案' : '停用方案')))))))
        if (tenantTab === 'connections') tenantContent = section('MCP 连接', [button('新增 MCP', 'mcp.save')], table('MCP 连接列表', ['MCP', '范围', '请求头 / 凭证', '操作'], tenant.resources.filter(item => item.kind === 'mcp' && matches(item.name)).map(item => h('tr', { key: item.id },
          h('td', null, item.name, h('div', { className: 'gooci-users-muted' }, item.config.url)), h('td', null, item.tenantId ? '当前租户' : '平台授权'),
          h('td', null, item.hasHeaders || tenant.bindings.find(binding => binding.resourceId === item.id)?.config.hasHeaders || tenant.bindings.find(binding => binding.resourceId === item.id)?.hasCredential ? '已加密配置' : '未配置'),
          h('td', null, h('div', { className: 'gooci-users-actions' }, (isPlatform || item.tenantId === tenantId) && button('管理配置', 'mcp.save', item), button('租户请求头与凭证', 'binding.put', item),
            (isPlatform || item.tenantId === tenantId) && h(Button, { size: 'sm', variant: 'ghost', disabled: busy, onClick: () => action('mcp.status', { tenantId: item.tenantId ?? tenantId, scope: item.tenantId ? 'tenant' : 'platform', id: item.id, disabled: !item.disabled }) }, item.disabled ? '启用' : '停用')))))))
        if (tenantTab === 'integrations' && isPlatform) tenantContent = h(IntegrationPanel, { key: tenantId, tenant, query: queries[queryKey] ?? '' })
        if (tenantTab === 'audit') tenantContent = section('授权与执行记录', [], table('审计记录', ['时间', '操作', '对象'], audit.slice(0, 30).filter(item => matches(item.action, item.target)).map(item => h('tr', { key: item.id }, h('td', null, new Date(item.createdAt).toLocaleString()), h('td', null, item.action), h('td', null, item.target ?? '')))))
      }
      const tenantName = (tenantReady ? tenant.tenant.name : (platform?.tenants ?? tenants).find(item => item.tenantId === tenantId)?.name) ?? '当前租户'
      let content
      if (tab === 'solutions') content = h(React.Fragment, null,
        summary('我的业务方案', loading ? '正在加载方案…' : `共 ${filteredSolutions.length} 个方案`),
        tenants.length > 1 && h('div', { className: 'gooci-rbac-select' }, h('label', { htmlFor: 'gooci-work-tenant' }, '当前工作租户'), h(DshSelect, { id: 'gooci-work-tenant', value: user?.tenantId, disabled: busy, onChange: switchTenant, options: tenants.map(item => ({ id: item.tenantId, name: item.name, disabled: item.disabled })) })),
        h('div', { className: 'gooci-rbac-cards' }, ...filteredSolutions.map(item => h('article', { key: item.id, className: 'gooci-rbac-card', 'aria-label': item.name },
          h('div', { className: 'gooci-rbac-card-top' }, h('span', { className: 'gooci-rbac-card-icon', 'aria-hidden': true }, h(IconAgentPresetOutlineMedium, { size: 24 })),
            h('div', { className: 'gooci-rbac-card-copy' },
              h('h3', { className: 'gooci-solution-card-title' }, h('span', { className: 'gooci-solution-card-name', title: item.name }, item.name),
                h('span', { className: 'gooci-solution-card-version', 'aria-label': `版本 ${item.version}` }, `v${item.version}`)),
              h('p', { className: 'gooci-users-muted' }, `${item.toolCount} 个工具 · ${item.mcpCount} 个 MCP`)),
            h(Tooltip, { label: '设为新会话方案', portal: true }, h(Button, { variant: 'ghost', size: 'sm', className: 'gooci-rbac-card-action', disabled: busy || !item.available,
              'aria-label': '设为新会话方案：' + item.name, onClick: () => selectSolution(item) }, h(IconPlusOutlineMedium, { size: 16 })))),
          h('p', { className: 'gooci-rbac-card-note' }, item.available ? '已授权 · 可用于新会话' : '依赖资源或连接未就绪，请联系管理员')))),
        !loading && !filteredSolutions.length && empty('暂无已授权方案，请联系租户管理员。', Boolean(query)))
      if (tab === 'resources') content = h(React.Fragment, null,
        h('div', { className: 'gooci-management-summary' }, h('div', { className: 'gooci-resource-filters', 'aria-label': '资源类型' },
          ...[{ id: 'all', name: '全部' }, ...Object.entries(resourceTypes).map(([id, name]) => ({ id, name }))].map(item => h(Pill, { key: item.id, active: resourceKind === item.id,
            'aria-pressed': resourceKind === item.id, onClick: () => setResourceKind(item.id) }, item.name))),
          h('span', { className: 'gooci-users-muted', 'aria-live': 'polite' }, loading ? '正在加载资源…' : `共 ${filteredResources.length} 项资源`)),
        h('div', { className: 'gooci-rbac-cards' }, ...filteredResources.map(item => h('article', { key: item.id, className: 'gooci-rbac-card gooci-resource-card', 'aria-label': item.name },
          h('div', { className: 'gooci-rbac-card-top' }, h('span', { className: 'gooci-rbac-card-icon', 'aria-hidden': true }, h(resourceIcons[item.kind] ?? IconDataOutlineMedium, { size: 24 })),
            h('div', { className: 'gooci-rbac-card-copy' }, h('h3', { title: item.name }, item.name), h('p', { className: 'gooci-users-muted', title: item.id }, `${resourceTypes[item.kind] ?? '资源'} · ${item.tenantId ? platform.tenants.find(tenant => tenant.tenantId === item.tenantId)?.name ?? '租户自建' : item.id}`)),
            h(Tag, { className: 'gooci-resource-card-status', tone: item.disabled ? 'neutral' : item.tenantId ? 'info' : 'success' }, item.disabled ? '已停用' : item.tenantId ? '租户自建' : '可授权')),
          h(Tooltip, { label: item.description ?? '', side: 'top', portal: true, maxWidth: 360, disabled: !item.description },
            h('p', { className: 'gooci-resource-description', tabIndex: item.description ? 0 : undefined }, item.description || '暂无用途说明')),
          h('div', { className: 'gooci-rbac-card-footer' },
            h(Tooltip, { label: '编辑描述', side: 'top', align: 'end', portal: true, disabled: busy },
              h(Button, { type: 'button', size: 'sm', variant: 'ghost', className: 'gooci-rbac-card-action', disabled: busy, 'aria-label': '编辑描述 ' + item.name,
                onClick: () => setEditing({ kind: 'resource.describe', row: item }) }, h(IconEditOutlineMedium, { size: 16 }))),
            item.kind === 'mcp' && h(Tooltip, { label: '管理配置', side: 'top', align: 'end', portal: true, disabled: busy },
              h(Button, { type: 'button', size: 'sm', variant: 'ghost', className: 'gooci-rbac-card-action', disabled: busy, 'aria-label': '管理配置',
                onClick: () => setEditing({ kind: 'mcp.save', row: item }) }, h(IconSettingsOutlineMedium, { size: 16 }))),
            h(Tooltip, { label: item.disabled ? '启用资源' : '停用资源', side: 'top', align: 'end', portal: true, disabled: busy },
              h(Button, { type: 'button', size: 'sm', variant: 'ghost', className: 'gooci-rbac-card-action', disabled: busy, 'aria-label': `${item.disabled ? '启用' : '停用'}资源 ${item.name}`,
                onClick: () => action('resource.status', { id: item.id, disabled: !item.disabled }) }, h(item.disabled ? IconPlayOutlineMedium : IconPauseOutlineMedium, { size: 16 }))))))),
        !loading && !filteredResources.length && empty('暂无平台资源，请先登记资源。', Boolean(query)))
      if (tab === 'tenants') content = isPlatform && !selectedTenant ? h(React.Fragment, null,
        summary('平台租户', loading ? '正在加载租户…' : `共 ${filteredTenants.length} 个租户`),
        h('div', { className: 'gooci-rbac-cards' }, ...filteredTenants.map(item => h('article', { key: item.tenantId, className: 'gooci-rbac-card', 'aria-label': item.name },
          h('div', { className: 'gooci-rbac-card-top' }, h('span', { className: 'gooci-rbac-card-icon', 'aria-hidden': true }, h(IconShieldOutlineMedium, { size: 24 })),
            h('div', { className: 'gooci-rbac-card-copy' }, h('h3', { title: item.name }, item.name), h('p', { className: 'gooci-users-muted' }, item.disabled ? '已停用' : '正常')),
            h(Button, { size: 'sm', variant: 'outline', disabled: busy, 'aria-label': '管理 ' + item.name, onClick: () => manageTenant(item.tenantId) }, '管理')),
          h('div', { className: 'gooci-rbac-card-footer' }, h('span', { className: 'gooci-users-muted' }, item.tenantId === user?.tenantId ? '当前工作租户' : '租户成员与资源授权'),
            h(Button, { size: 'sm', variant: 'ghost', disabled: busy || item.tenantId === user?.tenantId, 'aria-label': `${item.disabled ? '启用' : '停用'}租户 ${item.name}`,
              onClick: () => action('tenant.status', { tenantId: item.tenantId, disabled: !item.disabled }) }, item.disabled ? '启用' : '停用'))))),
        !loading && !filteredTenants.length && empty('暂无租户，请先创建租户。', Boolean(query))) : h(React.Fragment, null,
          h('div', { className: 'gooci-rbac-scope' }, isPlatform && h(Button, { variant: 'ghost', size: 'sm', disabled: pendingAction, onClick: () => manageTenant('') }, h(IconChevronLeftOutlineMedium, { size: 16 }), '全部租户'),
            h('strong', null, tenantName), h('span', { className: 'gooci-users-muted' }, '成员、角色和资源授权')),
          h('div', { className: 'gooci-tenant-navigation' }, h(SegmentedTabs, { className: 'gooci-tenant-tabs', label: '租户管理明细', items: tenantTabs, value: tenantTab, onChange: setTenantTab })),
          ...tenantTabs.map(item => h('div', { key: item.value, id: item.panelId, role: 'tabpanel', 'aria-labelledby': item.id, hidden: tenantTab !== item.value,
            tabIndex: 0, 'aria-busy': loading, className: 'gooci-management-tabpanel gooci-tenant-tabpanel' }, tenantTab === item.value && (tenantReady ? tenantContent :
              h('div', { className: 'gooci-tenant-loading', role: 'status' }, h('p', null, loading ? '正在加载租户明细…' : '暂时无法加载租户明细，请重试。'),
                !loading && h(Button, { variant: 'outline', onClick: () => load().catch(failure => setError(failure.message)) }, '重新加载租户明细'))))))
      return h('section', { className: 'gooci-users-panel gooci-management-panel', 'aria-label': MANAGEMENT_LABEL }, h('div', { className: 'gooci-users-content gooci-rbac-content' },
        h('header', { className: 'gooci-management-header' },
          h(SegmentedTabs, { className: 'gooci-management-tabs', label: MANAGEMENT_LABEL, items: tabs, value: tab, onChange: setTab }),
          h('div', { className: 'gooci-management-controls' }, search, ...controls,
            h(Tooltip, { label: '刷新', portal: true }, h(Button, { variant: 'ghost', className: 'gooci-management-icon-button', 'aria-label': '刷新', disabled: busy,
              onClick: () => load().catch(failure => setError(failure.message)) }, h(IconRefreshOutlineMedium, { size: 16 }))),
            h(Tooltip, { label: '返回对话', portal: true }, h(Button, { variant: 'ghost', className: 'gooci-management-icon-button', 'aria-label': '返回对话', onClick: back }, h(IconChevronLeftOutlineMedium, { size: 16 }))))),
        error && h('p', { className: 'gooci-users-error', role: 'alert' }, error),
        ...tabs.map(item => h('div', { key: item.value, id: item.panelId, role: 'tabpanel', 'aria-labelledby': item.id, hidden: tab !== item.value,
          tabIndex: 0, 'aria-busy': loading, className: 'gooci-management-tabpanel' }, tab === item.value && content)),
        editing && h(editing.kind === 'mcp.save' ? McpEditor : RbacEditor, { editing, tenant, platform, onClose: () => setEditing(null), onSaved: result => { setEditing(null); if (editing.kind === 'tenant.create') manageTenant(result.tenantId); else load().catch(failure => setError(failure.message)) } }),
        accountEditing && h(UserEditor, { editing: accountEditing, onClose: () => setAccountEditing(null), onSaved: () => { setAccountEditing(null); load().catch(failure => setError(failure.message)) } })))
    }
    function SidebarBrandMark({ size }) {
      // The square rail shows the first letter of the same supplied wordmark.
      return React.createElement('span', { className: 'gooci-logo gooci-logo--mark', role: 'img', 'aria-label': 'Gooci',
        style: { width: size, height: size } })
    }
    function SidebarBrandName() {
      return React.createElement('span', { className: 'gooci-logo gooci-logo--sidebar', role: 'img', 'aria-label': 'Gooci AIOS' })
    }
    function HeroBrandMark({ className }) {
      return React.createElement('span', { className: `${className ?? ''} gooci-logo gooci-logo--hero`, role: 'img', 'aria-label': 'Gooci AIOS' })
    }
    function ManagedModels() {
      const [catalog, setCatalog] = React.useState(null)
      const [error, setError] = React.useState('')
      const load = React.useCallback(async () => {
        try {
          const response = await fetch('/gooci/models')
          if (!response.ok) throw new Error('模型列表暂不可用，请稍后重试。')
          setCatalog(await response.json()); setError('')
        } catch (failure) { setError(failure.message) }
      }, [])
      React.useEffect(() => { load(); const timer = setInterval(load, 5000); return () => clearInterval(timer) }, [load])
      const rows = catalog?.providers.flatMap(provider => provider.models.map(model => ({ ...model, providerName: provider.name }))) ?? []
      return React.createElement('section', { style: { display: 'grid', gap: 16 } },
        React.createElement('h3', { style: { margin: 0, fontSize: 16, fontWeight: 500 } }, '模型'),
        React.createElement('p', { style: { margin: 0, color: 'var(--dsw-alias-label-secondary)' } }, '模型和 API Key 由超级管理员统一维护。你可以在会话中切换可用模型。'),
        error && React.createElement('p', { role: 'alert' }, error),
        !catalog && !error && React.createElement('p', null, '正在加载模型…'),
        catalog && !rows.length && React.createElement('p', null, '管理员尚未配置可用模型，请联系管理员。'),
        ...rows.map(model => React.createElement('div', { key: model.provider + '/' + model.id, style: { padding: '12px 0', borderBottom: '1px solid var(--dsw-alias-border-l2)' } },
          React.createElement('div', null, model.name),
          React.createElement('small', { style: { color: 'var(--dsw-alias-label-secondary)' } }, model.providerName),
        )),
        React.createElement(Button, { size: 'sm', variant: 'ghost', onClick: load, style: { justifySelf: 'start' } }, '刷新模型'),
      )
    }
    function usePrincipal() {
      const [user, setUser] = React.useState(null)
      React.useEffect(() => {
        const control = new AbortController()
        fetch('/auth/me', { signal: control.signal }).then(async response => {
          if (response.status === 401) { location.assign('/login'); return }
          if (response.ok) setUser((await response.json()).user)
        }).catch(() => {})
        return () => control.abort()
      }, [])
      return user
    }
    function LogoutIcon() {
      return React.createElement('svg', { width: 16, height: 16, viewBox: '0 0 16 16', fill: 'none', stroke: 'currentColor', strokeWidth: 1.3,
        strokeLinecap: 'round', strokeLinejoin: 'round', 'aria-hidden': true },
      React.createElement('path', { d: 'M6 3H3.5A1.5 1.5 0 0 0 2 4.5v7A1.5 1.5 0 0 0 3.5 13H6M6 8h8m-3-3 3 3-3 3' }))
    }
    const standaloneAccountState = Object.freeze({ accountVisible: true })
    const embeddedAccountState = Object.freeze({ accountVisible: false })
    const standaloneSubscribe = () => () => {}
    const standaloneSnapshot = () => standaloneAccountState
    const embeddedSnapshot = () => embeddedAccountState
    function Account({ wide }) {
      const ui = window.__GOOCI_EMBED__?.ui
      const state = React.useSyncExternalStore(ui?.subscribe ?? standaloneSubscribe,
        ui?.getSnapshot ?? (window.__GOOCI_EMBED__ ? embeddedSnapshot : standaloneSnapshot))
      // Unmount the account and any open portal menus together. The default
      // embed snapshot is installed before the native UI starts rendering.
      return state.accountVisible ? h(AccountDetails, { wide }) : null
    }
    function AccountDetails({ wide }) {
      const user = usePrincipal()
      const [busy, setBusy] = React.useState(false), [open, setOpen] = React.useState(false), [passwordOpen, setPasswordOpen] = React.useState(false)
      const logout = async () => {
        setBusy(true)
        try {
          const response = await fetch('/auth/logout', { method: 'POST' })
          if (response.ok || response.status === 401) signedOut()
        } finally { setBusy(false) }
      }
      return h(React.Fragment, null,
        h('div', { className: 'gooci-sidebar-account', 'data-wide': wide },
          h(Menu, { className: 'gooci-account-menu', open, side: 'top', portal: true, autoFocus: true,
            onClose: () => setOpen(false),
            items: [...(window.__GOOCI_EMBED__ ? [] : [{ id: 'password', label: '修改我的密码', disabled: busy }]), { id: 'logout', label: '退出登录', icon: h(LogoutIcon), disabled: busy }],
            onSelect: id => { setOpen(false); if (id === 'password') setPasswordOpen(true); else if (id === 'logout') logout() },
            anchor: h(Button, { variant: 'ghost', className: 'gooci-sidebar-account-trigger', disabled: busy || !user, 'aria-label': '账号菜单', 'aria-haspopup': 'menu', 'aria-expanded': open,
              onClick: () => setOpen(value => !value), onKeyDown: event => { if (event.key === 'ArrowUp' || event.key === 'ArrowDown') { event.preventDefault(); setOpen(true) } } },
              h('span', { className: 'gooci-sidebar-avatar', 'aria-hidden': true }, h(IconUserOutlineMedium, { size: 16 })),
              wide && h('span', { className: 'gooci-sidebar-user' }, h('span', { className: 'gooci-sidebar-username' }, user?.username ?? '正在加载…'),
                user && h('span', { className: 'gooci-sidebar-role' }, user.role === 'superadmin' ? '超级管理员' : user.tenantAdmin ? '租户管理员' : '普通用户')),
              wide && h(IconChevronDownOutlineMedium, { size: 14 })) }),
          wide && h(Tooltip, { label: user ? `${user.username} · 退出登录` : '退出登录', portal: true },
            h(Button, { variant: 'ghost', className: 'gooci-sidebar-logout', disabled: busy, 'aria-label': '退出登录', onClick: logout }, h(LogoutIcon)))),
        passwordOpen && h(UserEditor, { editing: { kind: 'own' }, onClose: () => setPasswordOpen(false), onSaved: () => setPasswordOpen(false) }))
    }
    function SettingsLauncher({ wide, settingsOpen, settingsShortcut, openSettings, t }) {
      const user = usePrincipal()
      return React.createElement('div', { className: 'gooci-settings-launcher', 'data-wide': wide },
        (user?.role === 'superadmin' || user?.tenantAdmin) && React.createElement(Tooltip, { label: t('trigger'), shortcutKeys: settingsShortcut?.keys, disabled: settingsOpen, portal: true },
          React.createElement('button', { type: 'button', className: 'gooci-sidebar-action', 'aria-label': t('trigger'),
            'aria-keyshortcuts': settingsShortcut?.aria, 'aria-haspopup': 'dialog', 'aria-expanded': settingsOpen, onClick: openSettings },
            React.createElement(IconSettingsOutlineMedium, { size: wide ? 16 : 18 }),
            wide && React.createElement('span', { className: 'gooci-sidebar-action-label' }, t('trigger')))),
        React.createElement(Account, { wide }))
    }
    return {
      inject: ['slots', 'layout'],
      async apply(ctx) {
        // Register before the first asynchronous request so the notice cannot
        // flash while /auth/me loads. Slot priority makes load order irrelevant.
        ctx.slots.inject('settings.onboarding', () => ctx.slots.register({
          name: 'settings.onboarding', id: 'welcome-notice', order: -100, priority: -100,
        }, SkipPreviewNotice))
        const principal = (await userApi('/auth/me')).user
        const canManage = principal.role === 'superadmin' || principal.tenantAdmin
        ctx.slots.inject('sidebar.brand.mark', () => ctx.slots.inject('sidebar.brand.name', function* () {
          yield ctx.slots.register({ name: 'sidebar.brand.mark' }, SidebarBrandMark)
          yield ctx.slots.register({ name: 'sidebar.brand.name' }, SidebarBrandName)
        }))
        ctx.slots.inject('conversation.hero.brand.mark', () => ctx.slots.register({ name: 'conversation.hero.brand.mark' }, HeroBrandMark))
        if (canManage) {
          ctx.slots.inject('main', () => ctx.slots.register({ name: 'main', key: RBAC_PANEL, inject: () => ({ back: () => ctx.layout.selectPanel(null) }) }, RbacPanel))
          // Native panel navigation follows New Session; Apps uses order -20.
          ctx.slots.inject('sidebar.panellist', () => ctx.slots.register({
            name: 'sidebar.panellist', id: RBAC_PANEL, order: -30, label: () => MANAGEMENT_LABEL,
          }, ({ size }) => h(IconAgentPresetOutlineMedium, { size })))
        }
        if (globalThis.__GOOCI_MODEL_POLICY__?.managed) ctx.slots.inject('settings.section', () => ctx.slots.register({
          name: 'settings.section', id: 'models', order: 10, label: () => '模型',
        }, ManagedModels))
        // The optional web launcher keeps the shell-owned Settings dialog and
        // keyboard shortcut, with account information after it in DOM order.
        if (!('dshDesktop' in globalThis)) ctx.slots.inject('settings.launcher', () => ctx.slots.register({
          name: 'settings.launcher', locale: 'settings',
        }, SettingsLauncher))
        // Shadow the whole settings shell for members, so native shortcuts and
        // onboarding cannot open its dialog. Account actions remain available.
        if (!canManage) ctx.slots.inject('sidebar.settings', () => ctx.slots.register({
          name: 'sidebar.settings', priority: -10,
        }, ({ wide }) => h(Account, { wide })))
        if (window.__GOOCI_EMBED__?.ui) ctx.effect(() => window.__GOOCI_EMBED__.ui.attach({
          toggleSidebar: () => ctx.layout.toggleSidebar(),
          showConversation: () => ctx.layout.selectPanel(null),
        }))
        // HTTP and WebSocket access are already revoked server-side. This only
        // sends a stale browser back to the login screen after session expiry.
        ctx.effect(() => {
          // Other tabs must discard their in-memory view when this browser
          // switches accounts. The server also revokes their old sockets.
          const changed = event => {
            if (event.key === 'gooci-auth-change') { sessionStorage.clear(); location.replace('/') }
          }
          addEventListener('storage', changed)
          const timer = setInterval(() => {
            fetch('/auth/me').then(response => {
              if (response.status === 401) location.assign('/login')
            }).catch(() => {})
          }, 30000)
          return () => { clearInterval(timer); removeEventListener('storage', changed) }
        })
      },
    }
  },
})
