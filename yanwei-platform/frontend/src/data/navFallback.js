export const FALLBACK_NAV = {
  landingCode: 'archive',
  groups: [
    {
      code: 'archive',
      name: '图档',
      entryCode: 'draw',
      items: [
        { code: 'archive', name: '图文档', path: '/archive', entryCode: 'draw' },
        { code: 'draw-fill', name: '图纸填参', path: '/draw-fill' },
        { code: 'draw-match', name: '图纸匹配', path: '/draw-match' },
        { code: 'print', name: '批量打印', path: '/print' },
        { code: 'permission', name: '权限密级', path: '/permission' }
      ]
    },
    {
      code: 'order',
      name: '订单',
      entryCode: 'order',
      items: [
        { code: 'orders', name: '销售订单', path: '/orders', entryCode: 'order' },
        { code: 'customers', name: '客户归档', path: '/customers' }
      ]
    },
    {
      code: 'qc',
      name: '质检',
      entryCode: 'qc',
      items: [
        { code: 'inspection', name: '质量检验', path: '/inspection', entryCode: 'qc' }
      ]
    },
    {
      code: 'ship',
      name: '发货',
      entryCode: 'delivery',
      items: [
        { code: 'delivery', name: '发货管理', path: '/delivery', entryCode: 'delivery' },
        { code: 'report', name: '报告中心', path: '/report', entryCode: 'report' },
        { code: 'delivery-board', name: '发货进度', path: '/delivery-board' },
        { code: 'due-board', name: '交期计划', path: '/due-board' },
        { code: 'delivery-records', name: '发货记录', path: '/delivery-records' }
      ]
    },
    {
      code: 'setup',
      name: '配置',
      entryCode: null,
      items: [
        { code: 'standard', name: '检验标准', path: '/standard' },
        { code: 'template', name: '报告模板', path: '/template' },
        { code: 'actors', name: '身份权限', path: '/actors' }
      ]
    }
  ]
}
