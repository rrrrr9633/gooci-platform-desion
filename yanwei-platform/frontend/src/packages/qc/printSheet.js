function esc(text) {
  return String(text ?? '').replace(/[&<>"']/g, (ch) => ({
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
    .meta { border: 1px solid #222; padding: 8px 10px; font-size: 12px; display: flex; justify-content: space-between; gap: 12px; }
    table { width: 100%; border-collapse: collapse; font-size: 12px; border: 1px solid #222; border-top: 0; }
    th, td { border: 1px solid #666; padding: 6px 8px; text-align: left; }
    th { background: #f6f4ee; }
    .ok { color: #2f6b45; font-weight: 700; }
    .bad { color: #8a3d35; font-weight: 700; }
    .sign { margin-top: 36px; display: flex; justify-content: space-between; font-size: 12px; }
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

function jobHtml(task) {
  const items = task.items || []
  const ok = task.conclusion && task.conclusion.indexOf('超差') < 0 && task.conclusion.indexOf('待') < 0
  const rows = items.map((it) => `<tr>
    <td>${esc(it.itemName)}</td>
    <td>${esc(it.stdText)}</td>
    <td>${esc([it.v1, it.v2, it.v3].filter(Boolean).join(' / '))} ${esc(it.unit || '')}</td>
    <td class="${it.judge === '合格' ? 'ok' : it.judge === '超差' ? 'bad' : ''}">${esc(it.judge)}</td>
  </tr>`).join('')
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><title>检验报告 ${esc(task.taskNo)}</title>
    <style>${pageCss()}</style></head><body>
    <section class="sheet">
      <div class="ttl">沈阳市延伟电力设备配件有限公司</div>
      <div class="sub">质 量 检 验 报 告</div>
      <div class="meta">
        <span>报告编号：${esc(task.reportNo || task.taskNo)}</span>
        <span>图号：${esc(task.dwgNo)}</span>
        <span>材质：${esc(task.material)}</span>
      </div>
      <table>
        <thead><tr><th>检验项目</th><th>标准区间</th><th>实测值</th><th>判定</th></tr></thead>
        <tbody>${rows}</tbody>
      </table>
      <div style="margin-top:16px;font-size:13px">结论：<b class="${ok ? 'ok' : 'bad'}">${esc(task.conclusion || '')}</b></div>
      <div class="sign">
        <span>检验员：${esc(task.inspector || '')}</span>
        <span>审核人：${esc(task.approver || '________')}</span>
        <span>日期：${esc(task.inspectDate || '')}</span>
      </div>
      <div class="stamp">${ok ? '合格' : '检验专用章'}</div>
      <div class="wm">延伟电力 · ${esc(task.inspector || '')} · ${esc(task.inspectDate || '')}</div>
    </section>
    </body></html>`
}

export function sendToPrinter(task) {
  const html = jobHtml(task)
  const frame = document.createElement('iframe')
  frame.setAttribute('aria-hidden', 'true')
  Object.assign(frame.style, {
    position: 'fixed',
    right: '0',
    bottom: '0',
    width: '0',
    height: '0',
    border: '0'
  })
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
