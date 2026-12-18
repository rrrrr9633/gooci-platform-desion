export function stClass(s) {
  return ({
    待检: 't-gray',
    检验中: 't-cyan',
    待审核: 't-orange',
    已生效: 't-green',
    已作废: 't-gray'
  })[s] || 't-gray'
}

export function judgeClass(s) {
  if (s === '合格') return 't-green'
  if (s === '超差') return 't-red'
  return 't-gray'
}

export function frozen(status) {
  return status === '已生效' || status === '已作废'
}
