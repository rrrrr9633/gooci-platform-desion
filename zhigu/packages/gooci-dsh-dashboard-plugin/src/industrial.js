/* Local SVG/CSS design system. Business values are inserted as text nodes. */
(() => {
  const ns = 'http://www.w3.org/2000/svg'
  let sequence = 0
  const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text !== undefined) e.textContent = text; return e }
  const svg = (tag, attrs = {}, text) => { const e = document.createElementNS(ns, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); if (text !== undefined) e.textContent = text; return e }
  const number = (n, precision) => n === null || n === undefined || n === '' ? '—' : Number.isFinite(Number(n)) ? Number(n).toLocaleString('zh-CN', { maximumFractionDigits: precision ?? 1, ...(precision === undefined ? {} : { minimumFractionDigits: precision }) }) : String(n)
  const numeric = n => n !== null && n !== undefined && n !== '' && Number.isFinite(Number(n))
  const palette = ['#00edb5', '#ff5266', '#ffc128', '#4c8bdf', '#00d9ff', '#ad9dff']
  const symbols = {
    chart: 'M27 59V43H35V59M43 59V33H51V59M59 59V23H67V59M27 34L43 25L51 29L67 17',
    target: 'M67 43A23 23 0 1 1 48 20M59 44A14 14 0 1 1 47 30M47 44L71 20M59 20H71V32',
    gear: 'M46 21V27M46 61V67M23 44H29M63 44H69M30 28L34 32M59 57L63 61M30 61L34 57M59 32L63 28M58 44A12 12 0 1 1 34 44A12 12 0 1 1 58 44',
    cube: 'M26 33L47 21L68 33V57L47 69L26 57ZM26 33L47 45L68 33M47 45V69M37 27L57 39',
    shield: 'M47 18C37 27 30 29 23 30V44C23 58 33 69 47 77C61 69 71 58 71 44V30C61 29 54 25 47 18ZM34 46L44 57L61 36',
    trophy: 'M33 22H61V40C61 54 33 54 33 40ZM33 27H24V36C24 45 30 46 35 46M61 27H70V36C70 45 65 46 60 46M47 51V65M35 68H59',
    alarm: 'M28 61H66L62 53V37C62 17 32 17 32 37L28 61ZM41 68H53M47 8V14M20 18L24 23M70 23L75 18',
    clipboard: 'M35 25H25V72H68V25H57M38 19H55V31H38ZM34 43H60M34 53H60M34 63H49',
    factory: 'M22 65V41L38 31V41L54 31V41L70 31V65ZM59 31V17H66V33M30 51H36M45 51H51M59 51H65',
  }
  function icon(name = 'cube') {
    const id = 'icon-' + ++sequence, s = svg('svg', { viewBox: '0 0 94 100', class: 'ind-icon', 'aria-hidden': 'true' }), defs = svg('defs'), g = svg('linearGradient', { id, x2: '.8', y2: '1' })
    g.append(svg('stop', { 'stop-color': '#06c8ff' }), svg('stop', { offset: '.4', 'stop-color': '#0758e3' }), svg('stop', { offset: '1', 'stop-color': '#002660' })); defs.append(g); s.append(defs)
    s.append(svg('path', { d: 'M8 67L47 90L86 67V75L47 98L8 75Z', fill: '#0055cb', stroke: '#1297ff' }), svg('path', { d: 'M13 16Q13 8 22 8H72Q81 8 81 16V65L47 85L13 65Z', fill: `url(#${id})`, stroke: '#49caff', 'stroke-width': '1.3' }), svg('path', { d: 'M18 20V62L47 79L76 62', fill: 'none', stroke: '#0b9cff', 'stroke-width': '1.5' }), svg('path', { d: symbols[name] ?? symbols.cube, fill: 'none', stroke: '#e4fcff', 'stroke-width': name === 'gear' ? 7 : 4, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' }))
    return s
  }
  function factory() {
    const s = svg('svg', { viewBox: '0 0 380 240', 'aria-label': '立体工厂示意图', role: 'img' })
    s.append(svg('ellipse', { cx: 190, cy: 192, rx: 175, ry: 34, fill: '#0578e2', opacity: .14 }), svg('path', { d: 'M15 176L176 90L368 175L203 236Z', fill: '#022c63', stroke: '#027fe3' }), svg('path', { d: 'M15 176V185L203 245V236L368 175V184L203 245', fill: 'none', stroke: '#06c7f8' }))
    for (const [x, y, w, h] of [[58, 115, 88, 64], [139, 94, 100, 80], [236, 142, 65, 40]]) {
      s.append(svg('path', { d: `M${x} ${y}l42 -23l${w} 38l-42 23Z`, fill: '#0966a0', stroke: '#17d7ff' }), svg('path', { d: `M${x} ${y}v${h}l${w} 38v-${h}Z`, fill: '#053d71', stroke: '#008bd1' }), svg('path', { d: `M${x + w} ${y + 38}l42 -23v${h}l-42 23Z`, fill: '#052648', stroke: '#008bd1' }))
      for (let i = 0; i < 4; i++) s.append(svg('path', { d: `M${x + 9 + i * 18} ${y + 18 + i * 7.5}v12l10 4v-12Z`, fill: '#3fe5ff', opacity: .9 }))
    }
    for (const x of [181, 204]) s.append(svg('path', { d: `M${x} 104V32l10 -6l10 5v72l-10 6ZM${x} 32l10 5l10 -6M${x + 10} 37v72`, fill: '#085889', stroke: '#45caff' }))
    for (let i = 0; i < 5; i++) s.append(svg('circle', { cx: 200 + i * 8, cy: 23 - i * 4, r: 5 + i, fill: '#25c9ff', opacity: .23 - i * .04 }))
    return s
  }
  function cubes() {
    const s = svg('svg', { viewBox: '0 0 140 130', class: 'ind-decoration', 'aria-hidden': 'true' })
    for (const [x, y, size] of [[8, 76, 35], [48, 52, 48], [91, 86, 28]]) {
      s.append(svg('path', { d: `M${x} ${y}l${size / 2} -${size / 3}l${size / 2} ${size / 3}l-${size / 2} ${size / 3}Z`, fill: '#1ac5ff55', stroke: '#68e6ff' }), svg('path', { d: `M${x} ${y}v-${size}l${size / 2} -${size / 3}l${size / 2} ${size / 3}v${size}l-${size / 2} ${size / 3}Z`, fill: '#087ed633', stroke: '#10bbff' }), svg('path', { d: `M${x} ${y - size}l${size / 2} ${size / 3}l${size / 2} -${size / 3}M${x + size / 2} ${y - size + size / 3}v${size}`, fill: 'none', stroke: '#70eaff' }))
    } return s
  }
  function frame() {
    const s = svg('svg', { class: 'ind-frame', viewBox: '0 0 600 280', preserveAspectRatio: 'none', 'aria-hidden': 'true' })
    s.append(svg('path', { d: 'M18 1H582L599 18V262L582 279H18L1 262V18Z', fill: 'none', stroke: '#1ca6eb', 'stroke-width': 1.3, 'vector-effect': 'non-scaling-stroke' }), svg('path', { d: 'M1 35V18L18 1H102M498 1H582L599 18V35M599 245V262L582 279H498M102 279H18L1 262V245', fill: 'none', stroke: '#66eaff', 'stroke-width': 3, 'vector-effect': 'non-scaling-stroke' }), svg('path', { d: 'M6 28V20L21 6H65M535 274H580L594 260V251', fill: 'none', stroke: '#f0fdff', 'stroke-width': 1.5, 'vector-effect': 'non-scaling-stroke' }))
    return s
  }
  function track(value, max = 100) {
    const t = el('div', 'ind-track'), i = el('i'); i.style.width = Math.max(0, Math.min(100, Number(value) / max * 100)) + '%'; t.append(i); return t
  }
  function progress(value, max, appearance) {
    const e = el('div', 'ind-progress'), label = el('div', 'ind-progress-label'); label.append(el('span', '', appearance.valueLabel ?? appearance.subtitle ?? '目标完成进度'), el('b', '', number(value / max * 100, appearance.precision ?? 1) + '%')); e.append(label, track(value, max)); return e
  }
  function statusAppearance(label) {
    if (/不合格|不良|故障|停机|报废|异常|超期|未处理/.test(label)) return { color: '#ff5266', symbol: '!', cls: 'ind-bad' }
    if (/维护|维修|保养|点检|待处理|处理中|生产中/.test(label)) return { color: '#ffc128', symbol: '⚒', cls: 'ind-warn' }
    if (/良品|合格|运行|使用中|已完成|已完工|已处理|已解决|正常/.test(label)) return { color: '#00edb5', symbol: /运行|使用中/.test(label) ? '▶' : '✓', cls: 'ind-good' }
    return { color: '#4c8bdf', symbol: '•••', cls: '' }
  }
  function gauge(w, row) {
    const a = w.appearance ?? {}, value = row[w.encoding.value], max = Number(row[a.targetField] ?? a.max ?? 100)
    if (!numeric(value) || !Number.isFinite(max) || max <= 0) return el('p', 'ind-empty', '暂无有效指标或目标值')
    const percent = Math.max(0, Math.min(100, Number(value) / max * 100)), box = el('div', 'ind-gauge'), s = svg('svg', { viewBox: '0 0 230 230' }), id = 'gauge-' + ++sequence, defs = svg('defs'), g = svg('linearGradient', { id, x2: '1', y2: '1' })
    g.append(svg('stop', { 'stop-color': '#0cf4be' }), svg('stop', { offset: '.45', 'stop-color': '#06e2ff' }), svg('stop', { offset: '1', 'stop-color': '#1984ff' })); defs.append(g); s.append(defs)
    for (const [r, stroke, width] of [[109, '#087ece', 1], [99, '#0551a0', 2], [81, '#0a3861', 25], [62, '#005d9b', 1]]) s.append(svg('circle', { cx: 115, cy: 115, r, fill: 'none', stroke, 'stroke-width': width }))
    s.append(svg('circle', { cx: 115, cy: 115, r: 81, fill: 'none', stroke: `url(#${id})`, 'stroke-width': 25, 'stroke-dasharray': `${percent * 5.0894} 509`, transform: 'rotate(-90 115 115)' }), svg('circle', { cx: 115, cy: 115, r: 95, fill: 'none', stroke: '#70edff', opacity: .8, 'stroke-width': 2, 'stroke-dasharray': `${percent * 5.969} 597`, transform: 'rotate(-90 115 115)' }), svg('text', { x: 115, y: 129, fill: '#7affd8', 'text-anchor': 'middle', 'font-size': 44, 'font-weight': 700 }, number(value, a.precision) + (a.unit ?? '%')))
    const d = el('div', 'ind-gauge-details'); d.append(el('strong', '', w.title))
    if (a.targetField) { const p = el('p'); p.append(el('span', '', '目标'), el('b', '', number(max))); d.append(p) }
    d.append(el('small', '', a.subtitle ?? '实时指标'))
    box.append(s, d); return box
  }
  function chart(w, rows, interact, width, height) {
    const type = w.component.type, a = w.appearance ?? {}, x = w.encoding.x, y = w.encoding.y
    const selected = rows.slice(0, type === 'pie' ? 10 : 60), nums = selected.map(r => Number(r[y]))
    if (selected.some(r => !numeric(r[y]))) return el('p', 'ind-empty', '指标包含空值或非数值，请检查数据')
    const s = svg('svg', { class: 'ind-chart', viewBox: `0 0 ${width} ${height}`, role: 'img', 'aria-label': w.title })
    const hit = (shape, row) => { shape.append(svg('title', {}, `${row[x]}：${number(row[y])}`)); if (interact) { shape.setAttribute('tabindex', '0'); shape.setAttribute('role', 'button'); shape.addEventListener('click', () => interact(row)); shape.addEventListener('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); interact(row) } }) } s.append(shape) }
    if (type === 'pie') {
      const sum = nums.reduce((n, v) => n + v, 0)
      if (sum <= 0 || nums.some(n => n < 0)) return el('p', 'ind-empty', '暂无有效占比数据')
      const cx = width * .26, cy = height / 2, r = Math.min(height * .36, width * .19), perimeter = 2 * Math.PI * r; let total = 0
      selected.forEach((row, i) => { const part = nums[i] / sum * perimeter; hit(svg('circle', { cx, cy, r, fill: 'none', stroke: palette[i % palette.length], 'stroke-width': r * .27, 'stroke-dasharray': `${Math.max(0, part - 3)} ${perimeter}`, 'stroke-dashoffset': -total, transform: `rotate(-90 ${cx} ${cy})` }), row); total += part; s.append(svg('rect', { x: width * .57, y: 14 + i * (height - 20) / selected.length, width: 10, height: 10, fill: palette[i % palette.length] }), svg('text', { x: width * .61, y: 25 + i * (height - 20) / selected.length, fill: '#d3eaff', 'font-size': 17 }, String(row[x]).slice(0, 12) + '  ' + number(row[y]))) })
      s.append(svg('text', { x: cx, y: cy + 3, fill: '#effaff', 'font-size': 36, 'text-anchor': 'middle', 'font-weight': 700 }, number(sum)), svg('text', { x: cx, y: cy + 30, fill: '#91bfdf', 'font-size': 17, 'text-anchor': 'middle' }, a.unit ?? '合计')); return s
    }
    const left = 64, right = width - 24, top = 25, dx = (right - left) / Math.max(1, selected.length), labelStep = Math.max(1, Math.ceil(selected.length / 10)), labelWidth = dx * labelStep,
      wrapLabels = selected.some((r, i) => i % labelStep === 0 && [...String(r[x])].reduce((n, c) => n + (c.charCodeAt(0) > 255 ? 16 : 9), 0) > labelWidth), bottom = height - (wrapLabels ? 47 : 34), max = Math.max(1, ...nums) * 1.18, min = Math.min(0, ...nums), yy = n => bottom - (n - min) / (max - min) * (bottom - top), id = 'chart-' + ++sequence
    const defs = svg('defs'), fill = svg('linearGradient', { id, x1: 0, x2: 0, y1: 0, y2: 1 }); fill.append(svg('stop', { 'stop-color': '#00cfff', 'stop-opacity': .8 }), svg('stop', { offset: 1, 'stop-color': '#0755f5', 'stop-opacity': .12 })); defs.append(fill); s.append(defs)
    for (let i = 0; i < 4; i++) { const n = min + (max - min) * i / 3, yv = yy(n); s.append(svg('line', { x1: left, x2: right, y1: yv, y2: yv, stroke: '#0e4f84', opacity: .55 }), svg('text', { x: left - 10, y: yv + 5, fill: '#a6c6e7', 'font-size': 14, 'text-anchor': 'end' }, number(n, 0))) }
    const points = selected.map((r, i) => [left + dx * (i + .5), yy(Number(r[y]))])
    if (['line', 'area'].includes(type)) {
      s.append(svg('polygon', { points: `${points[0][0]},${yy(0)} ${points.map(p => p.join(',')).join(' ')} ${points.at(-1)[0]},${yy(0)}`, fill: `url(#${id})`, opacity: .55 }), svg('polyline', { points: points.map(p => p.join(',')).join(' '), fill: 'none', stroke: '#02bfff', 'stroke-width': 6, opacity: .2 }), svg('polyline', { points: points.map(p => p.join(',')).join(' '), fill: 'none', stroke: '#67eaff', 'stroke-width': 2.5 }))
    }
    selected.forEach((row, i) => {
      const [xx, yv] = points[i], barWidth = Math.min(dx * .44, 42)
      if (type === 'bar' || selected.length <= 12) { const r = svg('rect', { x: xx - barWidth / 2, y: Math.min(yy(0), yv), width: barWidth, height: Math.max(1, Math.abs(yy(0) - yv)), fill: `url(#${id})`, stroke: '#11bfff', 'stroke-width': .6 }); if (type === 'bar') hit(r, row); else s.append(r) }
      if (type !== 'bar') hit(svg('circle', { cx: xx, cy: yv, r: 5, fill: '#e2ffff', stroke: '#12bfff', 'stroke-width': 2 }), row)
      if (selected.length <= 16) s.append(svg('text', { x: xx, y: yv - 13, fill: '#e4f5ff', 'font-size': 16, 'text-anchor': 'middle' }, number(row[y])))
      if (i % labelStep === 0) {
        const label = String(row[x]), count = Math.max(3, Math.floor(labelWidth / (/[^\x00-\xff]/.test(label) ? 16 : 9))), text = svg('text', { x: xx, y: height - (wrapLabels ? 25 : 9), fill: '#c4e0fa', 'font-size': 16, 'text-anchor': 'middle' })
        text.append(svg('title', {}, label))
        if (wrapLabels) { text.append(svg('tspan', { x: xx }, label.slice(0, count))); if (label.length > count) text.append(svg('tspan', { x: xx, dy: 19 }, label.slice(count, count * 2 - 1) + (label.length > count * 2 - 1 ? '…' : ''))) }
        else text.append(document.createTextNode(label.slice(0, 14)))
        s.append(text)
      }
    }); return s
  }
  function renderWidget(w, result, error, spec, width, height) {
    const a = w.appearance ?? {}, type = w.component.type, panel = el('section', 'ind-panel'), title = el('h2', 'ind-panel-title'), body = el('div', 'ind-body'), rows = window.dashboard.rows(result), unit = a.unit ?? ''
    panel.dataset.widget = w.id; panel.dataset.compact = w.layout.w <= 4 ? 'true' : 'false'; panel.style.setProperty('--accent', a.accent ?? '#00dfff')
    title.append(icon(a.icon ?? ({ metric: 'chart', ranking: 'trophy', table: 'clipboard', text: 'factory' }[type] ?? 'chart')), el('span', '', w.title ?? w.id)); panel.append(frame(), title, body)
    panel.style.gridColumn = `${w.layout.x + 1} / span ${w.layout.w}`; panel.style.gridRow = `${w.layout.y + 1} / span ${w.layout.h}`
    const interactions = spec.interactions.filter(i => i.widgetId === w.id), interact = interactions.length ? row => { for (const i of interactions) window.dashboard.setFilter(i.filterId, row[i.field]) } : null
    if (type === 'text') {
      if (a.variant === 'factory') { const f = el('div', 'ind-factory'); f.append(factory(), el('p', '', w.text ?? a.subtitle ?? '')); body.append(f) }
      else body.append(el('p', 'ind-text', w.text ?? ''))
      return panel
    }
    if (error || !rows.length) { body.append(el('p', 'ind-empty' + (error ? ' ind-error' : ''), error ?? '当前筛选下暂无数据')); return panel }
    if (type === 'metric') {
      const value = rows[0][w.encoding.value]
      if (a.variant === 'gauge') { title.remove(); body.append(gauge(w, rows[0])); return panel }
      if (a.variant === 'safety') { const safe = el('div', 'ind-safety'), info = el('div'), v = el('strong', 'ind-value', number(value, a.precision)); v.append(el('span', 'ind-unit', ' ' + unit)); info.append(el('p', '', a.subtitle ?? '连续安全天数'), v); safe.append(info, icon('shield')); body.append(safe); return panel }
      if (a.variant === 'quality') {
        const split = el('div', 'ind-quality')
        const primary = el('div'), secondary = el('div'), other = a.columns?.[0]
        primary.append(el('p', '', a.subtitle ?? '良品率'), el('strong', 'ind-value', number(value, a.precision) + unit), icon('shield'))
        if (other) secondary.append(el('p', '', other.label), el('strong', 'ind-value', number(rows[0][other.field])), icon('cube'))
        for (const [i, c] of (a.columns ?? []).slice(1).entries()) { const line = el('small'); line.append(el('span', '', c.label), el('b', '', number(rows[0][c.field]))); (i % 2 ? secondary : primary).append(line) }
        split.append(primary, secondary); body.append(split); return panel
      }
      panel.classList.add('ind-metric'); const v = el('div', 'ind-value-row'); v.append(el('strong', 'ind-value', number(value, a.precision)), el('span', 'ind-unit', unit)); body.append(v)
      if (a.variant === 'progress' && numeric(rows[0][a.progressField] ?? value) && Number(rows[0][a.targetField] ?? a.max ?? 100) > 0) body.append(progress(Number(rows[0][a.progressField] ?? value), Number(rows[0][a.targetField] ?? a.max ?? 100), a))
      else {
        const footer = el('div', 'ind-metric-footer'), spark = svg('svg', { class: 'ind-spark', viewBox: '0 0 90 40', 'aria-hidden': 'true' })
        // Decorative motif, deliberately unlabeled: these bars are not a data trend.
        for (let i = 0; i < 9; i++) spark.append(svg('rect', { x: i * 10, y: 38 - [14, 22, 17, 28, 21, 35, 26, 38, 29][i], width: 6, height: [14, 22, 17, 28, 21, 35, 26, 38, 29][i], fill: i % 2 ? '#008dff' : '#00ceef' }))
        footer.append(spark)
        if (a.trendField && numeric(rows[0][a.trendField])) footer.append(el('span', '', a.subtitle ?? '较昨日'), el('strong', '', `${Number(rows[0][a.trendField]) > 0 ? '+' : ''}${number(rows[0][a.trendField])}% ${Number(rows[0][a.trendField]) > 0 ? '↑' : '↓'}`))
        else footer.append(el('small', '', a.subtitle ?? '实时数据'))
        body.append(footer)
      }
      if (a.icon === 'cube' || a.icon === 'gear') body.append(cubes())
    } else if (a.variant === 'status') {
      if (rows.some(r => !numeric(r[w.encoding.y]) || Number(r[w.encoding.y]) < 0)) { body.append(el('p', 'ind-empty', '状态数量需为有效的非负数')); return panel }
      const statuses = el('div', 'ind-statuses'), sum = rows.reduce((n, r) => n + (numeric(r[w.encoding.y]) ? Number(r[w.encoding.y]) : 0), 0)
      for (const row of rows.slice(0, 6)) {
        const c = el('div', 'ind-state'), h = el('div', 'ind-state-head'), d = el('div'), percent = sum ? Number(row[w.encoding.y]) / sum * 100 : 0
        const state = statusAppearance(String(row[w.encoding.x]))
        c.style.setProperty('--accent', state.color); h.append(el('span', 'ind-state-orb', state.symbol)); d.append(el('h3', '', String(row[w.encoding.x])), el('b', '', number(row[w.encoding.y])), el('span', 'ind-unit', unit)); h.append(d); c.append(h, el('small', '', number(percent, 1) + '%'), track(percent)); if (interact) { c.tabIndex = 0; c.setAttribute('role', 'button'); c.onclick = () => interact(row); c.onkeydown = e => { if (e.key === 'Enter') interact(row) } } statuses.append(c)
      } body.append(statuses); if (rows.length > 6) body.append(el('small', '', `仅显示前6项，占比按本次返回的 ${rows.length} 项计算`))
    } else if (type === 'table') {
      const wrap = el('div', 'ind-table-wrap'), table = el('table', 'ind-table'), head = el('thead'), hr = el('tr'), tbody = el('tbody'), columns = a.columns?.length ? a.columns : result.columns.map(c => ({ field: c.name, label: c.name }))
      columns.forEach(c => hr.append(el('th', '', c.label))); head.append(hr); table.append(head, tbody)
      for (const row of rows) { const tr = el('tr'); for (const c of columns) { const v = row[c.field], td = el('td'); td.title = v === null ? '' : String(v)
        if (c.format === 'progress' && numeric(v)) { const p = el('div', 'ind-table-progress'); p.style.setProperty('--accent', Number(v) >= 100 ? '#72ffd1' : Number(v) < 30 ? '#ffc62c' : '#00dfff'); p.append(track(Number(v)), el('span', '', number(v, 0) + '%')); td.append(p) }
        else { td.textContent = c.format === 'number' ? number(v) : v ?? '—'; if (c.format === 'status') td.className = statusAppearance(String(v)).cls }
        tr.append(td) } tbody.append(tr) } wrap.append(table); body.append(wrap)
      if (result.meta?.truncated || result.meta?.offset) {
        const controls = el('div', 'ind-table-note'), offset = result.meta.offset ?? 0, size = result.meta.pageSize ?? 50, prev = el('button', '', '上一页'), next = el('button', '', '下一页')
        prev.disabled = offset === 0; next.disabled = !result.meta.truncated || offset + size > 100000
        prev.onclick = () => window.dashboard.setPage(w.datasetId, Math.max(0, offset - size)); next.onclick = () => window.dashboard.setPage(w.datasetId, offset + size)
        controls.append(prev, el('span', '', `第 ${Math.floor(offset / size) + 1} 页 · ${rows.length} 行`), next); body.append(controls)
      }
    } else if (type === 'ranking') {
      const rank = el('div', 'ind-ranking'), ordered = [...rows].sort((a, b) => Number(b[w.encoding.y]) - Number(a[w.encoding.y])).slice(0, 10), max = Math.max(1, ...ordered.map(r => Number(r[w.encoding.y])))
      ordered.forEach((row, i) => { const r = el('div', 'ind-rank'); r.append(el('span', 'ind-rank-badge', i + 1), el('span', 'ind-rank-name', row[w.encoding.x]), track(Number(row[w.encoding.y]), max), el('span', 'ind-rank-value', number(row[w.encoding.y]))); if (interact) { r.tabIndex = 0; r.setAttribute('role', 'button'); r.onclick = () => interact(row); r.onkeydown = e => { if (e.key === 'Enter') interact(row) } } rank.append(r) }); body.append(rank)
    } else body.append(chart(w, rows, interact, Math.max(100, width - 40), Math.max(80, height - 88)))
    return panel
  }
  window.renderIndustrial = (root, spec) => {
    const page = el('div', 'industrial'), header = el('header', 'ind-header'), title = el('h1', '', spec.title), time = el('time'), subtitle = el('small', '', spec.presentation.subtitle ?? '精益生产 · 数字制造 · 高效协同'), chrome = svg('svg', { viewBox: '0 0 1920 90', preserveAspectRatio: 'none', 'aria-hidden': 'true' })
    chrome.append(svg('path', { d: 'M0 18H630L695 81H1225L1290 18H1920M0 65H590L618 81H680M1240 81H1302L1330 65H1920', fill: 'none', stroke: '#09baff', 'stroke-width': 2 }), svg('path', { d: 'M620 1L700 76H1220L1300 1M0 12H60L110 58H580M1340 58H1810L1860 12H1920', fill: 'none', stroke: '#0573d2', 'stroke-width': 1 }), svg('path', { d: 'M695 81H1225', stroke: '#7cffff', 'stroke-width': 4 }))
    for (let i = 0; i < 5; i++) for (const x of [550 - i * 24, 1270 + i * 24]) chrome.append(svg('path', { d: `M${x} 30h16l20 22h-16Z`, fill: i % 2 ? '#0b79ed' : '#05c3ff', opacity: 1 - i * .12 }))
    header.append(chrome, time, title, subtitle)
    const grid = el('div', 'ind-grid'), foot = el('footer', 'ind-foot'), note = el('span', '', spec.presentation.footnote ?? ''), live = el('span', 'ind-live', '等待数据'); foot.append(note, live)
    const totalRows = Math.max(...spec.widgets.map(w => w.layout.y + w.layout.h)), width = spec.presentation.width, height = spec.presentation.height, gridHeight = height - 131
    grid.style.gridTemplateRows = `repeat(${totalRows},minmax(0,1fr))`; page.append(header, grid, foot); root.append(page)
    const tick = () => { const now = new Date(); time.textContent = now.toLocaleDateString('zh-CN', { timeZone: 'Asia/Shanghai' }) + '  ' + now.toLocaleTimeString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) }; tick(); setInterval(tick, 1000)
    window.dashboard.onData(({ data, errors, loading }) => {
      grid.replaceChildren(...spec.widgets.map(w => renderWidget(w, data[w.datasetId], loading.includes(w.datasetId) ? '正在加载数据…' : errors[w.datasetId], spec, (width - 48 - 23 * 16) / 24 * w.layout.w + (w.layout.w - 1) * 16, (gridHeight - (totalRows - 1) * 16) / totalRows * w.layout.h + (w.layout.h - 1) * 16)))
      const partial = Object.keys(errors).length > 0
      live.className = partial ? 'ind-foot-error' : 'ind-live'; live.textContent = loading.length ? `正在加载 ${spec.datasets.length - loading.length}/${spec.datasets.length}` : partial ? '部分数据不可用' : '数据已更新 ' + new Date().toLocaleTimeString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })
    })
  }
})()
