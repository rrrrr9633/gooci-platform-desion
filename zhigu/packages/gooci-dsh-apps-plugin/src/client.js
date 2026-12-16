window.__ModuleLoader__.load({ id: '@gooci/dsh-apps-plugin', factory(require) {
  const React = require('react'), h = React.createElement
  const { Button, Menu, SegmentedTabs, IconChevronDownOutlineMedium, IconChevronLeftOutlineMedium, IconChevronRightOutlineMedium, IconRefreshOutlineMedium, IconAgentPresetOutlineMedium } = require('@deepseek-ai/dsh-client-ui-primitives')
  const PANEL = 'gooci-apps'
  function AppsIcon({ size = 16 }) {
    return h('svg', { width: size, height: size, viewBox: '0 0 16 16', fill: 'none', stroke: 'currentColor', strokeWidth: 1.3, 'aria-hidden': true },
      ...[[2, 2], [9, 2], [2, 9], [9, 9]].map(([x, y]) => h('rect', { key: x + ':' + y, x, y, width: 5, height: 5, rx: 1.2 })))
  }
  function Select({ value, defaultValue = '', onChange, items, name, disabled, 'aria-label': ariaLabel }) {
    const [selected, setSelected] = React.useState(defaultValue), [open, setOpen] = React.useState(false)
    const current = value ?? selected, option = items.find(item => item.id === current)
    return h('span', { className: 'gooci-apps-select' }, name && h('input', { type: 'hidden', name, value: current }),
      h(Menu, { open, portal: true, autoFocus: true, selectedId: current, onClose: () => setOpen(false),
        items: [{ id: '', label: '请选择' }, ...items.map(item => ({ id: item.id, label: item.name, disabled: item.disabled }))],
        onSelect: id => { setSelected(id); setOpen(false); onChange?.(id) },
        anchor: h(Button, { variant: 'outline', disabled, className: 'gooci-apps-select-trigger', 'aria-label': ariaLabel, 'aria-haspopup': 'menu', 'aria-expanded': open,
          onClick: () => setOpen(!open), onKeyDown: e => { if (['ArrowDown', 'ArrowUp'].includes(e.key)) { e.preventDefault(); setOpen(true) } } },
          h('span', null, option?.name ?? '请选择'), h(IconChevronDownOutlineMedium, { size: 16 })) }))
  }
  return { Select, inject: ['slots', 'layout'], apply(ctx) {
    const renderers = new Map(), listeners = new Set()
    let catalog = null, selected = null, pageId = null, error = '', disposed = false, pending, controller
    let state = { items: [], selected: null, pageId: null, error: '', revision: '', scope: '' }
    const subscribe = listener => { listeners.add(listener); return () => listeners.delete(listener) }
    const getSnapshot = () => state
    const emit = () => {
      const items = (catalog?.items ?? []).filter(app => renderers.has(app.id))
      const app = items.find(app => app.id === selected)
      if (!app) { selected = null; pageId = null }
      else if (!app.pages.some(page => page.id === pageId)) pageId = app.defaultPage
      state = { items, selected, pageId, error, revision: catalog?.revision ?? '', scope: catalog ? catalog.tenantId + ':' + catalog.userId : '' }
      for (const listener of listeners) listener()
    }
    const refresh = () => {
      if (disposed) return Promise.resolve()
      if (pending) return pending
      controller = new AbortController()
      pending = (async () => {
        try {
          const response = await fetch('/gooci/apps', { cache: 'no-store', signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]) })
          if (!response.ok) throw Error(response.status === 401 ? '登录已失效，请重新登录。' : '暂时无法确认应用权限，请重试。')
          const next = await response.json()
          if (disposed) return
          const changed = JSON.stringify(next) !== JSON.stringify(catalog) || error
          if (catalog && (next.tenantId !== catalog.tenantId || next.userId !== catalog.userId)) { selected = null; pageId = null }
          catalog = next; error = ''
          if (changed) emit()
        } catch (failure) {
          if (disposed) return
          // Do not retain a previously allowed view when current authority is unknown.
          catalog = null; selected = null; pageId = null; error = failure.message; emit()
        } finally { pending = null }
      })()
      return pending
    }
    const open = async (id, requestedPage) => {
      await refresh()
      if (disposed) return
      const app = state.items.find(app => app.id === id)
      if (!app || requestedPage && !app.pages.some(page => page.id === requestedPage)) return
      selected = id; pageId = requestedPage ?? app.defaultPage; emit(); ctx.layout.selectPanel(PANEL)
    }
    const back = () => { selected = null; pageId = null; emit() }
    ctx.provide('goociApps', Object.freeze({
      // Client registrations supply UI only. Server authorization is always required.
      register(id, { component, icon = IconAgentPresetOutlineMedium }) {
        if (typeof id !== 'string' || typeof component !== 'function' || renderers.has(id)) throw Error('Invalid or duplicate application UI: ' + id)
        const registration = { component, icon }; renderers.set(id, registration); emit(); void refresh()
        return () => { if (renderers.get(id) === registration) { renderers.delete(id); emit() } }
      },
      refresh, open,
    }))
    function AppCenter() {
      const current = React.useSyncExternalStore(subscribe, getSnapshot)
      const app = current.items.find(app => app.id === current.selected), renderer = app && renderers.get(app.id)
      const tabs = app?.pages.map(page => ({ value: page.id, label: page.label, id: `gooci-app-${app.id}-${page.id}`, panelId: `gooci-app-${app.id}-content` }))
      return h('section', { className: 'gooci-apps-page', 'aria-label': '应用中心' },
        h('header', { className: 'gooci-apps-header' }, h('div', null,
          app && h(Button, { variant: 'ghost', size: 'sm', icon: h(IconChevronLeftOutlineMedium, { size: 14 }), onClick: back, className: 'gooci-apps-back' }, '全部应用'),
          h('h1', null, app?.name ?? '应用'), h('p', null, app?.description ?? '选择应用，开始处理你的业务。')),
          h('div', { className: 'gooci-apps-actions' }, h(Button, { variant: 'ghost', icon: h(IconRefreshOutlineMedium, { size: 16 }), onClick: () => { void refresh() }, 'aria-label': '刷新应用权限' }, '刷新'),
            h(Button, { variant: 'outline', onClick: () => ctx.layout.selectPanel(null) }, '返回对话'))),
        current.error && h('div', { className: 'gooci-apps-empty', role: 'alert' }, h('p', null, current.error), h(Button, { variant: 'outline', onClick: () => { void refresh() } }, '重试')),
        !current.error && !app && (current.items.length ? h('div', { className: 'gooci-apps-grid' }, ...current.items.map(item => {
          const Icon = renderers.get(item.id).icon
          return h('button', { type: 'button', key: item.id, className: 'gooci-apps-card', onClick: () => { void open(item.id) }, 'aria-label': '打开' + item.name },
            h('span', { className: 'gooci-apps-card-icon' }, h(Icon, { size: 22 })),
            h('span', { className: 'gooci-apps-card-copy' }, h('strong', null, item.name), h('span', null, item.description)),
            h(IconChevronRightOutlineMedium, { size: 16 }))
        })) : h('div', { className: 'gooci-apps-empty', role: 'status' }, h(AppsIcon, { size: 28 }), h('p', null, '当前没有可用应用'), h('small', null, '应用授权变更后会自动更新。'))),
        app && renderer && h(React.Fragment, null,
          h(SegmentedTabs, { label: app.name + '页面', items: tabs, value: current.pageId, onChange: id => { void open(app.id, id) }, className: 'gooci-apps-tabs' }),
          h('div', { id: `gooci-app-${app.id}-content`, role: 'tabpanel', 'aria-labelledby': `gooci-app-${app.id}-${current.pageId}`, className: 'gooci-apps-content' },
            h(renderer.component, { key: `${current.scope}:${app.id}`, app, pageId: current.pageId, accessRevision: current.revision, refreshAccess: refresh }))))
    }
    ctx.slots.inject('main', () => ctx.slots.register({ name: 'main', key: PANEL }, AppCenter))
    ctx.slots.inject('sidebar.panellist', () => {
      let remove
      const sync = () => {
        if (state.items.length && !remove) remove = ctx.slots.register({ name: 'sidebar.panellist', id: PANEL, order: -20, label: () => '应用' }, AppsIcon)
        else if (!state.items.length && remove) { remove(); remove = undefined }
      }
      const unsubscribe = subscribe(sync); sync()
      return () => { unsubscribe(); remove?.() }
    })
    ctx.effect(() => {
      const update = () => { if (document.visibilityState !== 'hidden') void refresh() }
      const timer = setInterval(update, 5000)
      addEventListener('focus', update); addEventListener('gooci:access-changed', update); document.addEventListener('visibilitychange', update)
      const unsubscribe = ctx.layout.panelInfo.subscribe(() => { if (ctx.layout.panelInfo.getSnapshot().activePanelId === PANEL) void refresh() })
      void refresh()
      return () => { disposed = true; controller?.abort(); clearInterval(timer); unsubscribe(); removeEventListener('focus', update); removeEventListener('gooci:access-changed', update); document.removeEventListener('visibilitychange', update) }
    })
  } }
} })
