function esc(text) {
  return String(text ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
  }[ch]))
}

function sheetsOf(items) {
  const sheets = []
  for (const row of items) {
    const copies = Math.max(1, Number(row.copies) || 1)
    for (let i = 1; i <= copies; i += 1) sheets.push({ row, copy: i, copies })
  }
  return sheets
}

function pageCss(set) {
  const paper = set.paper === 'A4' ? 'A4' : 'A3'
  const scale = set.scale === '适合纸张' ? 'contain' : set.scale === '85%' ? '0.85' : '1'
  return `
    @page { size: ${paper} landscape; margin: 12mm; }
    html, body { margin: 0; background: #fff; font-family: "PingFang SC", "Microsoft YaHei", sans-serif; }
    .sheet {
      page-break-after: always;
      position: relative;
      box-sizing: border-box;
      height: calc(100vh - 24mm);
      border: 1px solid #222;
      padding: 16px 18px;
      overflow: hidden;
      transform: scale(${scale === 'contain' ? 1 : scale});
      transform-origin: top left;
    }
    .sheet:last-child { page-break-after: auto; }
    .meta { font-size: 12px; color: #444; }
    .ttl { position: absolute; left: 16%; top: 40%; font-size: 36px; color: #1c1d21; }
    .stamp {
      position: absolute; right: 28px; bottom: 56px;
      border: 2px solid #8a3d35; color: #8a3d35;
      padding: 6px 12px; transform: rotate(-12deg); font-weight: 700; opacity: 0.7;
    }
    .foot { position: absolute; left: 18px; right: 18px; bottom: 14px; display: flex; justify-content: space-between; font-size: 11px; color: #555; }
    .wm {
      position: absolute; inset: 18% 8%;
      display: grid; place-items: center;
      color: rgba(28, 29, 33, 0.08); font-size: 22px;
      transform: rotate(-18deg); pointer-events: none;
    }
  `
}

function sheetHtml(sheet, set) {
  const row = sheet.row
  const wm = set.watermark
    ? `<div class="wm">${esc(set.watermarkText || '受控')}</div>`
    : ''
  return `<section class="sheet">
    <div class="meta">图号：${esc(row.dwgNo)}　版本：${esc(row.version)} / 受控　第 ${sheet.copy} / ${sheet.copies} 份</div>
    <div class="ttl">${esc(row.previewTitle || row.name || row.dwgNo)}</div>
    <div class="stamp">受控</div>
    <div class="foot">
      <span>沈阳市延伟电力设备配件有限公司</span>
      <span>受控版本 · 仅限生产使用</span>
    </div>
    ${wm}
  </section>`
}

function jobHtml(items, set) {
  const sheets = sheetsOf(items)
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><title>打印</title>
    <style>${pageCss(set)}</style></head><body>
    ${sheets.map((sheet) => sheetHtml(sheet, set)).join('')}
    </body></html>`
}

export function sendToPrinter(items, set) {
  const html = jobHtml(items, set)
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
  return sheetsOf(items).length
}

export function openPrintPreview(items, set) {
  const win = window.open('', '_blank')
  if (!win) return 0
  win.document.write(jobHtml(items, set))
  win.document.close()
  return sheetsOf(items).length
}
