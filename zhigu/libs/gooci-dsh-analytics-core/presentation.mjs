import { Script } from 'node:vm'

// Parse only. Model-authored code is never executed in the server process.
export function validatePresentation(value, fail) {
  if (value === undefined) return undefined
  if (!value || !['industrial', 'code'].includes(value.mode)) fail('INVALID_SPEC', '大屏呈现模式必须为 industrial 或 code。')
  const width = value.width ?? 1920, height = value.height ?? 1080
  if (![width, height].every(n => Number.isInteger(n) && n >= 320 && n <= 3840)) fail('INVALID_SPEC', '设计画布尺寸需为 320–3840 的整数。')
  const result = { mode: value.mode, width, height }
  for (const key of ['html', 'css', 'js', 'subtitle', 'footnote']) {
    if (value[key] === undefined) continue
    if (typeof value[key] !== 'string' || value[key].length > (['subtitle', 'footnote'].includes(key) ? 2000 : 120000)) fail('INVALID_SPEC', `呈现字段 ${key} 无效或过长。`)
    result[key] = value[key]
  }
  if (value.mode === 'code') {
    if (!result.html?.trim()) fail('INVALID_SPEC', '代码大屏需要 HTML 内容。')
    try { new Script(result.js ?? '', { filename: 'dashboard.js' }) } catch (e) { fail('INVALID_SPEC', '大屏 JavaScript 语法错误：' + e.message) }
  }
  else if (result.html || result.js) fail('INVALID_SPEC', '工业模板可通过 css 调整样式；自定义 HTML/JS 请使用 code 模式。')
  return result
}

export function validateAppearance(value, fail) {
  if (value === undefined) return
  if (!value || typeof value !== 'object' || Array.isArray(value)) fail('INVALID_SPEC', '组件外观必须为对象。')
  if (value.variant && !['default', 'gauge', 'progress', 'status', 'factory', 'safety', 'quality'].includes(value.variant)) fail('INVALID_SPEC', '组件外观类型无效。')
  if (value.accent && !/^#[0-9a-f]{6}$/i.test(value.accent)) fail('INVALID_SPEC', '组件强调色需为六位十六进制颜色。')
  if (value.precision !== undefined && (!Number.isInteger(value.precision) || value.precision < 0 || value.precision > 4)) fail('INVALID_SPEC', '数值精度需为 0–4。')
  if (value.max !== undefined && (!Number.isFinite(value.max) || value.max <= 0)) fail('INVALID_SPEC', '进度最大值必须大于零。')
  if (value.columns !== undefined && (!Array.isArray(value.columns) || value.columns.length > 20 || value.columns.some(c => !c || typeof c.field !== 'string' || typeof c.label !== 'string' || c.format && !['text', 'number', 'progress', 'status'].includes(c.format)))) fail('INVALID_SPEC', '表格列定义无效。')
  for (const key of ['unit', 'icon', 'subtitle', 'valueLabel', 'targetField', 'progressField', 'trendField']) if (value[key] !== undefined && (typeof value[key] !== 'string' || value[key].length > 240)) fail('INVALID_SPEC', `组件外观字段 ${key} 无效。`)
}
