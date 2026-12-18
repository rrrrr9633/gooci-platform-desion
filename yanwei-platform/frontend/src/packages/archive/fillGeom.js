export function labelOf(code) {
  if (!code) return ''
  if (/^l\d$/i.test(code)) return 'ℓ' + String(code).slice(1)
  return String(code)
}

export function valueStyle(anchor) {
  const nx = Number(anchor?.nx) || 0
  const ny = Number(anchor?.ny) || 0
  if (anchor?.axis === 'v') {
    return { left: nx + '%', top: ny + '%', transform: 'translate(-50%, calc(-100% - 4px))' }
  }
  return { left: nx + '%', top: ny + '%', transform: 'translate(6px, -50%)' }
}

export function handleStyle(anchor) {
  const nx = Number(anchor?.nx) || 0
  const ny = Number(anchor?.ny) || 0
  return { left: nx + '%', top: ny + '%', transform: 'translate(-50%, -50%)' }
}

export function pctOfEvent(ev, el) {
  const box = el.getBoundingClientRect()
  if (!box.width || !box.height) return { nx: 0, ny: 0 }
  return {
    nx: Math.round(((ev.clientX - box.left) / box.width) * 1000) / 10,
    ny: Math.round(((ev.clientY - box.top) / box.height) * 1000) / 10
  }
}

export function parseSpecTable(text) {
  const lines = String(text || '').split(/\r?\n/).map((ln) => ln.trim()).filter(Boolean)
  if (!lines.length) return { cols: [], specs: [] }
  const split = (ln) => ln.split(/\t|,|，/).map((x) => x.trim()).filter((x, i, a) => !(x === '' && i === a.length - 1))
  const head = split(lines[0]).map((h) => h.replace(/^ℓ/, 'l'))
  const specIdx = head.findIndex((h) => /规格|spec|d×l|dxl/i.test(h))
  const qtyIdx = head.findIndex((h) => /数量|qty/i.test(h))
  const cols = head.filter((_, i) => i !== specIdx && i !== qtyIdx)
  const specs = []
  for (let i = 1; i < lines.length; i += 1) {
    const cells = split(lines[i])
    const spec = specIdx >= 0 ? cells[specIdx] : cells[0]
    if (!spec) continue
    const values = {}
    head.forEach((h, idx) => {
      if (idx === specIdx || idx === qtyIdx) return
      if (cells[idx] != null && cells[idx] !== '') values[h] = cells[idx]
    })
    specs.push({
      spec,
      qty: qtyIdx >= 0 ? Number(cells[qtyIdx]) || 0 : 0,
      values,
      sortNo: i * 10
    })
  }
  return { cols, specs }
}

export const DEFAULT_COLS = ['d1', 'd2', 'd3', 'd4', 'd5', 'd6', 'l1', 'l2', 'l3', 'l4', 'l5', 'l6', 'l7', 'C', 'L']

export function ocrPayload(tpl) {
  if (!tpl) return null
  return { imageKind: tpl.imageKind, imageBody: tpl.imageBody, cols: tpl.cols || DEFAULT_COLS }
}

export function imageSrc(tpl) {
  if (!tpl) return ''
  if (tpl.imageKind === 'svg' && tpl.imageBody && !String(tpl.imageBody).startsWith('data:')) {
    return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(tpl.imageBody)
  }
  return tpl.imageBody || ''
}
