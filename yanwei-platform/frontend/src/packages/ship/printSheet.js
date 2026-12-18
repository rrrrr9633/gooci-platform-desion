function esc(text) {
  return String(text ?? '').replace(/[\u0026\u003c\u003e\"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
  })[ch])
}

function pageCss() {
  return `
    @page { size: A4; margin: 14mm; }
    html, body { margin: 0; background: #fff; font-family: "PingFang SC", "Microsoft YaHei", sans-serif; color: #1c1d21; }
    .sheet { position: relative; box-sizing: border-box; min-height: calc(100vh - 28mm); padding: 8px 4px; }
    .ttl { text-align: center; font-size: 16px; font-weight: 700; }
    .sub { text-align: center; font-size: 13px; margin: 4px 0 14px; }
    .meta { font-size: 12px; line-height: 2; border-top: 1px solid #222; padding-top: 8px; }
    .ok { color: #2f6b45; font-weight: 700; }
    .stamp {
      position: absolute; right: 28px; bottom: 56px;
      width: 72px; height: 72px; border: 2px solid #8a3d35; color: #8a3d35;
      border-radius: 50%; display: grid; place-items: center;
      transform: rotate(-12deg); font-weight: 700; opacity: 0.7; font-size: 12px;
    }
    .wm {
      position: absolute; inset: 22% 10%;
      display: grid; place-items: center;
      color: rgba(28, 29, 33, 0.08); font-size: 22px;
      transform: rotate(-18deg); pointer-events: none;
    }
  `
}

function jobHtml(rpt, reprint) {
  const title = rpt.rptType === '材质单' ? '材 质 单' : rpt.rptType === '质量检验报告' ? '质 量 检 验 报 告' : '产 品 合 格 证'
  const extra = reprint ? '<div class="wm">补打</div>' : `<div class="wm">延伟电力 · ${esc(rpt.operator || '')} · ${esc(rpt.shipNo || '')}</div>`
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><title>${esc(rpt.rptNo)}</title>
    <style>${pageCss()}</style></head><body>
    <section class="sheet">
      <div class="ttl">沈阳市延伟电力设备配件有限公司</div>
      <div class="sub">${title}</div>
      <div class="meta">
        产品名称：${esc(rpt.name)}<br>
        图号：${esc(rpt.dwgNo)}<br>
        规格：${esc(rpt.spec)}<br>
        材质：${esc(rpt.material)}<br>
        批次：${esc(rpt.batchNo)}<br>
        数量：${esc(rpt.qty)} 件<br>
        报告编号：${esc(rpt.rptNo)}
      </div>
      <div style="margin-top:16px;font-size:13px">结论：<b class="ok">本产品经检验合格，准予出厂。</b></div>
      <div class="stamp">合格</div>
      ${extra}
    </section>
    </body></html>`
}

export function printReports(list, reprint) {
  const html = (list || []).map((r) => jobHtml(r, reprint)).join('')
  const frame = document.createElement('iframe')
  frame.setAttribute('aria-hidden', 'true')
  Object.assign(frame.style, { position: 'fixed', right: '0', bottom: '0', width: '0', height: '0', border: '0' })
  document.body.appendChild(frame)
  const doc = frame.contentDocument
  doc.open()
  doc.write(html)
  doc.close()
  const win = frame.contentWindow
  const done = () => { if (frame.parentNode) frame.parentNode.removeChild(frame) }
  win.onafterprint = done
  const run = () => {
    win.focus()
    win.print()
    window.setTimeout(done, 1000)
  }
  if (doc.readyState === 'complete') run()
  else frame.onload = run
}
