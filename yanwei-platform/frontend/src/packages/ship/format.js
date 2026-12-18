export function stClass(s) {
  return ({
    草稿: 't-orange',
    已发货: 't-green',
    待生成: 't-orange',
    已生成: 't-green',
    已补打: 't-cyan',
    未生成: 't-gray',
    已生效: 't-green',
    待审核: 't-orange',
    检验中: 't-cyan',
    待检: 't-gray',
    已下达: 't-blue',
    生产中: 't-cyan',
    部分发货: 't-orange',
    待确认: 't-gray',
    逾期: 't-red',
    今日: 't-orange',
    已延后: 't-blue'
  })[s] || 't-gray'
}

export function qcTag(no, status) {
  if (!no) return '无检验单'
  return no + ' ' + (status || '')
}
