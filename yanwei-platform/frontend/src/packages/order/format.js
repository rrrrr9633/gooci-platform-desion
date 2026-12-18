export function money(n) {
  if (n == null || n === '') return '—'
  return '¥' + Number(n).toLocaleString('zh-CN', { maximumFractionDigits: 0 })
}

export function typeClass(s) {
  if (s === '急单') return 't-red'
  if (s === '备品备件') return 't-purple'
  if (s === '修复件') return 't-cyan'
  return 't-gray'
}

export function typeLabel(s) {
  if (s === '急单') return '急'
  if (s === '备品备件') return '备品'
  if (s === '修复件') return '修复'
  return '正常'
}

export function stClass(s) {
  return ({
    待确认: 't-gray',
    已下达: 't-blue',
    生产中: 't-cyan',
    部分发货: 't-orange',
    已发货: 't-green',
    已关闭: 't-gray'
  })[s] || 't-gray'
}

export function payClass(s) {
  if (s === '已结清') return 't-green'
  if (s === '部分回款') return 't-orange'
  return 't-gray'
}

export function dwgClass(s) {
  return s === '临时' ? 't-orange' : 't-blue'
}
