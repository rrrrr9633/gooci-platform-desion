/* Trusted host. Generated HTML/JS runs only in the opaque-origin child canvas. */
(() => {
  'use strict'
  const embeddedUrl = document.documentElement.dataset.goociPlayerUrl
  const viewUrl = new URL(embeddedUrl ?? location.href)
  const id = viewUrl.pathname.split('/')[3], pinned = viewUrl.searchParams.get('versionId')
  const base = '/gooci/analytics/artifacts/' + encodeURIComponent(id), $ = id => document.getElementById(id)
  let detail, values = {}, pages = {}, timer, generation = 0, controller, filterVersion
  let canvas, canvasVersion, channel, canvasReady = false, pendingData, interactionTimer, lastInteraction = 0
  const node = (tag, text, attrs = {}) => { const e = document.createElement(tag); if (text !== undefined) e.textContent = String(text); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); return e }
  const svg = (tag, attrs = {}, text) => { const e = document.createElementNS('http://www.w3.org/2000/svg', tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); if (text !== undefined) e.textContent = String(text); return e }
  const display = v => v === null || v === undefined ? '—' : typeof v === 'object' ? JSON.stringify(v) : String(v)
  async function api(path = '', body, signal) {
    const request = embeddedUrl ? window.parent.__DSH_TRANSPORT__?.fetch : window.fetch
    if (!request) throw Object.assign(Error('嵌入登录已失效，请从业务系统重新进入。'), { status: 401 })
    const response = await request(base + path, { signal, ...(body === undefined ? {} : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }) })
    const value = await response.json()
    if (!response.ok) throw Object.assign(Error(value.message || '数据暂不可用'), { status: response.status })
    return value
  }
  function destroyCanvas() {
    clearTimeout(interactionTimer); interactionTimer = null; channel?.port1.close(); channel?.port2.close(); channel = null
    canvas?.remove(); canvas = null; canvasVersion = null; canvasReady = false; pendingData = null
  }
  function showCanvas(spec, results, failures) {
    if (canvasVersion !== detail.version.id) {
      destroyCanvas(); $('widgets').replaceChildren()
      canvasVersion = detail.version.id
      canvas = node('iframe', undefined, { title: spec.title + ' · 设计画布', class: 'gd-canvas', sandbox: 'allow-scripts', referrerpolicy: 'no-referrer' })
      channel = new MessageChannel()
      const thisChannel = channel, thisCanvas = canvas
      let loaded = false
      channel.port1.onmessage = ({ data }) => {
        if (channel !== thisChannel || !data || typeof data !== 'object') return
        if (data.type === 'ready') { canvasReady = true; if (pendingData) thisChannel.port1.postMessage(pendingData); return }
        if (data.type === 'error') { $('status').textContent = '页面运行错误：' + String(data.message ?? '').slice(0, 600); return }
        if (!['filter', 'refresh', 'page'].includes(data.type)) return
        if (data.type === 'page') {
          if (!spec.datasets.some(b => b.id === data.id) || !Number.isInteger(data.offset) || data.offset < 0 || data.offset > 100000) return
          pages[data.id] = data.offset
        }
        if (data.type === 'filter') {
          const f = spec.filters.find(f => f.id === data.id)
          if (!f || !['string', 'number', 'boolean'].includes(typeof data.value) || String(data.value).length > 1000) return
          if (f.type === 'number' && (typeof data.value !== 'number' || !Number.isFinite(data.value))) return
          if (f.type === 'select' && !f.options?.some(o => (typeof o === 'object' ? o.value : o) === data.value)) return
          values[f.id] = data.value; pages = {}
          for (const input of $('filters').elements) if (input.name === f.id) input.value = data.value
        }
        // Coalesce UI changes; generated scripts cannot create a hot query loop.
        if (interactionTimer) return
        interactionTimer = setTimeout(() => { interactionTimer = null; lastInteraction = Date.now(); void refresh() }, Math.max(200, 2000 - (Date.now() - lastInteraction)))
      }
      canvas.onload = () => {
        if (canvas !== thisCanvas) return
        if (loaded) { destroyCanvas(); $('status').textContent = '画布导航已停止，请刷新重试。'; return }
        loaded = true
        thisCanvas.contentWindow.postMessage({ type: 'gooci:canvas:init', spec }, '*', [thisChannel.port2])
      }
      canvas.srcdoc = goociCanvasDocument; $('widgets').append(canvas)
    }
    pendingData = { type: 'data', data: Object.fromEntries(results), errors: Object.fromEntries([...failures].map(([k, v]) => [k, v.message])), loading: spec.datasets.filter(b => !results.has(b.id) && !failures.has(b.id)).map(b => b.id), filters: { ...values } }
    if (canvasReady) channel.port1.postMessage(pendingData)
  }
  function filterControls(spec) {
    if (filterVersion === detail.version.id) return
    filterVersion = detail.version.id; values = {}; pages = {}; $('filters').replaceChildren()
    for (const f of spec.filters) {
      const label = node('label', f.label ?? f.id), input = node(f.type === 'select' ? 'select' : 'input')
      input.name = f.id
      if (f.type === 'select') for (const option of f.options ?? []) input.append(node('option', typeof option === 'object' ? option.label ?? option.value : option, { value: typeof option === 'object' ? option.value : option }))
      else input.type = f.type === 'date' ? 'date' : f.type === 'number' ? 'number' : 'text'
      if (f.default !== undefined) { input.value = f.default; values[f.id] = f.default }
      else if (f.type === 'select' && f.options?.length) values[f.id] = typeof f.options[0] === 'object' ? f.options[0].value : f.options[0]
      input.addEventListener('change', () => {
        values[f.id] = f.type === 'number' ? Number(input.value) : f.type === 'select' ? (f.options ?? []).map(o => typeof o === 'object' ? o.value : o).find(v => String(v) === input.value) : input.value
        pages = {}; void refresh()
      })
      label.append(input); $('filters').append(label)
    }
  }
  function interact(widget, columns, row) {
    for (const interaction of detail.version.spec.interactions.filter(i => i.widgetId === widget.id)) {
      const value = row[columns.findIndex(c => c.name === interaction.field)]
      values[interaction.filterId] = value
      for (const input of $('filters').elements) if (input.name === interaction.filterId) input.value = value ?? ''
    }
    pages = {}; void refresh()
  }
  const palette = ['#42ceb8', '#5d9cec', '#b192f4', '#f3bf6b', '#e57e94', '#8dd38b']
  function chart(widget, result) {
    const type = widget.component.type, e = svg('svg', { viewBox: '0 0 640 240', role: 'img', 'aria-label': widget.title })
    const xi = result.columns.findIndex(c => c.name === widget.encoding.x), yi = result.columns.findIndex(c => c.name === widget.encoding.y)
    const rows = result.rows.slice(0, type === 'pie' || type === 'ranking' ? 20 : 100), nums = rows.map(r => Number(r[yi]))
    if (nums.some(n => !Number.isFinite(n))) return node('p', '此图表包含无法绘制的数值，请检查指标类型。', { class: 'gd-warning' })
    if (type === 'pie' && nums.some(n => n < 0)) return node('p', '饼图不支持负数，请更换图表类型。')
    const max = Math.max(1, ...nums), min = Math.min(0, ...nums), y = n => 200 - (n - min) / (max - min) * 170, dx = 560 / Math.max(rows.length, 1)
    const hit = (shape, row, i) => {
      shape.append(svg('title', {}, display(row[xi]) + '：' + display(row[yi])))
      if (detail.version.spec.interactions.some(j => j.widgetId === widget.id)) { shape.setAttribute('tabindex', '0'); shape.style.cursor = 'pointer'; shape.addEventListener('click', () => interact(widget, result.columns, row)); shape.addEventListener('keydown', ev => { if (ev.key === 'Enter') interact(widget, result.columns, row) }) }
      e.append(shape)
    }
    if (type === 'pie') {
      const sum = nums.reduce((a, b) => a + b, 0); if (!sum) return node('p', '当前数据合计为零。')
      let angle = -Math.PI / 2
      rows.forEach((row, i) => {
        const delta = nums[i] / sum * Math.PI * 2, next = angle + delta
        const shape = delta >= Math.PI * 2 - 1e-8 ? svg('circle', { cx: 155, cy: 115, r: 85, fill: palette[i % 6] }) : svg('path', { d: `M155 115 L${155 + 85 * Math.cos(angle)} ${115 + 85 * Math.sin(angle)} A85 85 0 ${delta > Math.PI ? 1 : 0} 1 ${155 + 85 * Math.cos(next)} ${115 + 85 * Math.sin(next)} Z`, fill: palette[i % 6] })
        hit(shape, row, i); if (i < 10) e.append(svg('text', { x: 285, y: 28 + i * 20, fill: palette[i % 6], 'font-size': 13 }, display(row[xi]) + ' · ' + display(row[yi]))); angle = next
      })
    } else if (type === 'ranking') {
      rows.sort((a, b) => Number(b[yi]) - Number(a[yi])).forEach((row, i) => {
        const yy = 12 + i * 215 / rows.length
        e.append(svg('text', { x: 0, y: yy + 12, fill: 'currentColor', 'font-size': 12 }, display(row[xi]).slice(0, 15)))
        hit(svg('rect', { x: 150, y: yy, width: Math.max(0, Number(row[yi]) / max * 350), height: Math.min(16, 180 / rows.length), fill: palette[0] }), row, i)
        e.append(svg('text', { x: 520, y: yy + 12, fill: 'currentColor', 'font-size': 12 }, display(row[yi])))
      })
    } else {
      e.append(svg('line', { x1: 40, x2: 610, y1: y(0), y2: y(0), stroke: 'currentColor', opacity: .2 }))
      for (const value of [min, max]) e.append(svg('text', { x: 0, y: y(value) + 5, fill: 'currentColor', 'font-size': 11 }, Number(value.toPrecision(4))))
      if (type === 'line' || type === 'area') {
        const points = rows.map((r, i) => `${40 + dx * (i + .5)},${y(Number(r[yi]))}`).join(' ')
        if (type === 'area') e.append(svg('polygon', { points: `${40 + dx / 2},${y(0)} ${points} ${40 + dx * (rows.length - .5)},${y(0)}`, fill: palette[0], opacity: .18 }))
        e.append(svg('polyline', { points, fill: 'none', stroke: palette[0], 'stroke-width': 3 }))
      }
      rows.forEach((row, i) => {
        const xx = 40 + dx * (i + .5), yy = y(Number(row[yi]))
        hit(type === 'bar' ? svg('rect', { x: xx - dx * .3, y: Math.min(yy, y(0)), width: dx * .6, height: Math.max(1, Math.abs(y(0) - yy)), fill: palette[i % 6] }) : svg('circle', { cx: xx, cy: yy, r: 4, fill: palette[0] }), row, i)
        if (i % Math.max(1, Math.ceil(rows.length / 8)) === 0) e.append(svg('text', { x: xx, y: 224, fill: 'currentColor', 'font-size': 11, 'text-anchor': 'middle' }, display(row[xi]).slice(0, 12)))
      })
    }
    if (result.rows.length > rows.length) e.append(svg('text', { x: 400, y: 240, fill: 'currentColor', 'font-size': 11 }, `仅绘制前 ${rows.length} 条，请聚合数据`))
    return e
  }
  function widgetView(w, result, failure) {
    const card = node('section', undefined, { class: 'gd-widget', 'data-widget': w.id }), l = w.layout
    card.style.gridColumn = `${l.x + 1} / span ${l.w}`; card.style.gridRow = `${l.y + 1} / span ${l.h}`
    card.append(node('h2', w.title ?? w.id))
    if (w.component.type === 'text') { card.append(node('p', w.text)); return card }
    if (failure) { card.append(node('p', failure.message, { class: 'gd-warning', role: 'alert' })); return card }
    if (!result?.rows.length) { card.append(node('p', '当前筛选下暂无数据。', { class: 'gd-empty' })); return card }
    if (w.component.type === 'metric') { card.append(node('strong', display(result.rows[0][result.columns.findIndex(c => c.name === w.encoding.value)]), { class: 'gd-metric' })); if (result.rows.length > 1) card.append(node('small', '显示首行指标；请确认聚合口径。')) }
    else if (w.component.type === 'table') {
      const wrap = node('div', undefined, { class: 'gd-table-wrap' }), table = node('table'), head = node('thead'), tr = node('tr'), body = node('tbody')
      result.columns.forEach(c => tr.append(node('th', c.name))); head.append(tr); table.append(head)
      for (const row of result.rows) { const r = node('tr'); row.forEach(v => r.append(node('td', display(v)))); body.append(r) } table.append(body); wrap.append(table); card.append(wrap)
      const controls = node('div', undefined, { class: 'gd-actions' }), prev = node('button', '上一页'), next = node('button', '下一页'), offset = pages[w.datasetId] ?? 0
      prev.disabled = offset === 0; next.disabled = !result.meta.truncated
      prev.onclick = () => { pages[w.datasetId] = Math.max(0, offset - (result.meta.pageSize ?? 50)); void refresh() }; next.onclick = () => { pages[w.datasetId] = offset + (result.meta.pageSize ?? 50); void refresh() }
      controls.append(prev, node('span', '第 ' + (offset / (result.meta.pageSize ?? 50) + 1) + ' 页'), next); card.append(controls)
    } else card.append(chart(w, result))
    card.append(node('small', `更新于 ${new Date(result.meta.fetchedAt).toLocaleTimeString()}${result.meta.truncated ? ' · 结果已截断' : ''}`))
    return card
  }
  async function refresh() {
    clearTimeout(timer); controller?.abort(); controller = new AbortController()
    const signal = controller.signal, current = ++generation
    $('status').textContent = '正在刷新数据…'
    try {
      detail = await api(pinned ? '?versionId=' + encodeURIComponent(pinned) : '', undefined, signal)
      if (current !== generation) return
      const spec = detail.version.spec
      if (canvasVersion && canvasVersion !== detail.version.id) destroyCanvas()
      document.title = spec.title; $('title').textContent = spec.title; document.body.dataset.theme = spec.theme.preset
      document.body.classList.toggle('gd-player-canvas', Boolean(spec.presentation))
      $('widgets').dataset.display = spec.layout.display; filterControls(spec)
      const results = new Map(), failures = new Map()
      const progressive = Boolean(spec.presentation && !canvas)
      if (progressive) showCanvas(spec, results, failures)
      let next = 0
      const queryBinding = async b => {
        const table = spec.widgets.some(w => w.datasetId === b.id && w.component.type === 'table')
        try { const offset = pages[b.id] ?? 0, result = await api('/query', { versionId: detail.version.id, bindingId: b.id, filters: values, pageSize: table ? 50 : 500, offset }, signal); result.meta.offset = offset; results.set(b.id, result) }
        catch (e) { if ([401, 403, 404].includes(e.status)) throw e; failures.set(b.id, e) }
        if (current !== generation || signal.aborted) return
        $('status').textContent = `正在加载数据 ${results.size + failures.size}/${spec.datasets.length}…`
        if (progressive) showCanvas(spec, results, failures)
      }
      // Match the gateway's per-user concurrency. Otherwise queued requests can
      // exhaust their timeouts before the MCP has even started executing them.
      await Promise.all(Array.from({ length: Math.min(2, spec.datasets.length) }, async () => {
        while (next < spec.datasets.length && !signal.aborted) await queryBinding(spec.datasets[next++])
      }))
      if (current !== generation) return
      if (spec.presentation) showCanvas(spec, results, failures)
      else { destroyCanvas(); $('widgets').replaceChildren(...spec.widgets.map(w => widgetView(w, results.get(w.datasetId), failures.get(w.datasetId)))) }
      $('status').textContent = `${detail.version.id === detail.artifact.publishedVersionId ? '已发布' : '草稿预览'} · 版本 ${detail.version.version} · ${failures.size ? '部分数据不可用' : '数据已更新'}`
      timer = setTimeout(() => { if (!document.hidden) void refresh() }, spec.refresh.intervalSeconds * 1000)
    } catch (error) {
      if (current !== generation || error.name === 'AbortError') return
      if ([401, 403, 404].includes(error.status)) { destroyCanvas(); $('widgets').replaceChildren(); $('filters').replaceChildren(); $('title').textContent = '大屏不可访问'; controller.abort() }
      $('status').textContent = ($('widgets').childElementCount ? '刷新失败，当前显示上次成功数据 · ' : '') + error.message
      if (![401, 403, 404].includes(error.status)) timer = setTimeout(() => { if (!document.hidden) void refresh() }, 30000)
    }
  }
  $('filters').onsubmit = e => e.preventDefault()
  $('refresh').onclick = () => { void refresh() }
  $('fullscreen').onclick = () => { (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen()).catch(() => { $('status').textContent = '浏览器未允许全屏。' }) }
  document.addEventListener('visibilitychange', () => { if (document.hidden) { clearTimeout(timer); controller?.abort() } else void refresh() })
  addEventListener('pagehide', () => { clearTimeout(timer); controller?.abort(); destroyCanvas() })
  void refresh()
})()
