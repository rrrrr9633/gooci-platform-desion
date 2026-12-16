import { readFile } from 'node:fs/promises'
import { randomBytes } from 'node:crypto'

export async function canvasDocument() {
  const files = await Promise.all(['industrial.css', 'industrial.js', 'canvas-runtime.js'].map(name => readFile(new URL(name, import.meta.url), 'utf8')))
  const nonce = randomBytes(18).toString('base64')
  const csp = `default-src 'none'; script-src 'nonce-${nonce}'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'`
  return `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="${csp}"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:#020b1b;color:#e7f6ff;font-family:Arial,'PingFang SC','Microsoft YaHei',sans-serif}*{box-sizing:border-box}#canvas{position:absolute;left:50%;top:50%;transform-origin:center;overflow:hidden}#canvas-error{position:fixed;bottom:0;background:#501a27;color:#fff;z-index:100;font:14px/1.6 sans-serif}#canvas-error:empty{display:none}${files[0]}</style></head><body><main id="canvas"></main><div id="canvas-error" role="alert"></div><script nonce="${nonce}">${(files[1] + ';\n' + files[2]).replace(/<\/script/gi, '<\\/script')}</script></body></html>`
}
