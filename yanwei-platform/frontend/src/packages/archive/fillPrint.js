import { valueStyle, imageSrc } from './fillGeom'
import { identity } from '../../shell/identity'

function esc(text) {
  return String(text ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
  }[ch]))
}

function pageCss() {
  return `
    @page { size: A3 landscape; margin: 10mm; }
    html, body { margin: 0; background: #fff; font-family: "PingFang SC", "Microsoft YaHei", sans-serif; }
    .sheet { position: relative; width: 100%; }
    .sheet img { width: 100%; display: block; }
    .val {
      position: absolute; color: #1e6fd9; font: italic 700 15px "Times New Roman", serif;
      white-space: nowrap; pointer-events: none;
    }
    .mark { position: absolute; left: 24px; top: 18px; font-size: 13px; }
    .wm {
      position: absolute; inset: 22% 10%; display: grid; place-items: center;
      color: rgba(28,29,33,.08); font-size: 22px; transform: rotate(-18deg); pointer-events: none;
    }
  `
}

export function printFill(tpl, spec) {
  const src = imageSrc(tpl)
  const values = spec?.values || {}
  const vals = (tpl.anchors || []).map((a) => {
    const v = values[a.code]
    if (v == null || v === '' || v === '—') return ''
    const st = valueStyle(a)
    return `<div class="val" style="left:${st.left};top:${st.top};transform:${st.transform}">${esc(v)}</div>`
  }).join('')
  const mark = `双头螺柱 ${esc(spec?.spec || '')} / ${esc(tpl.dwgNo || '')}`
  const html = `<!doctype html><html><head><meta charset="utf-8"><title>${esc(tpl.dwgNo)} ${esc(spec?.spec)}</title>
    <style>${pageCss()}</style></head><body>
    <section class="sheet">
      <div class="mark">${mark} · ${esc(spec?.qty || 0)} 件</div>
      <img src="${src}" alt="">
      ${vals}
      <div class="wm">延伟电力 · ${esc(identity.name)} · ${new Date().toISOString().slice(0, 10)}</div>
    </section>
    <script>window.onload=function(){window.print()}<\/script>
    </body></html>`
  const w = window.open('', '_blank')
  if (!w) return
  w.document.write(html)
  w.document.close()
}
