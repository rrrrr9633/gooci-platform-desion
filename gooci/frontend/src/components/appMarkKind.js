const KIND_BY_CODE = {
  EXT_PDM: 'pdm',
  EXT_PACK_AI: 'pack',
  EXT_CAD: 'cad',
  EXT_WEEK: 'week',
  EXT_WORK: 'work',
  EXT_YANWEI_ARCHIVE: 'yanwei-archive',
  EXT_YANWEI_QUALITY: 'yanwei-quality',
  EXT_YANWEI_ORDER: 'yanwei-order',
  EXT_YANWEI_REPORT: 'yanwei-report',
  APP_AFTER: 'after',
  APP_WORK: 'work',
  APP_MONITOR: 'monitor',
  APP_WMS: 'wms',
  APP_TRACE: 'trace',
  APP_ENERGY: 'energy',
  APP_MAINT: 'maint',
  APP_EQKB: 'eqkb',
  APP_DRAW: 'draw',
  APP_ESOP: 'esop',
  APP_SAFETY: 'safety',
  APP_VISIT: 'visit',
  APP_EDLP: 'edlp',
  APP_RDKB: 'rdkb',
  APP_APS: 'aps',
  APP_VOUCHER: 'voucher',
  APP_RECON: 'recon',
  APP_OA: 'oa'
}

const YANWEI_BY_NAME = {
  图文档管理: 'yanwei-archive',
  质量检验: 'yanwei-quality',
  订单管理: 'yanwei-order',
  报告生成器: 'yanwei-report'
}

const KIND_BY_NAME = {
  ...YANWEI_BY_NAME,
  设备故障预测: 'pdm',
  礼盒包装AI: 'pack',
  CAD拆解: 'cad',
  周计划: 'week',
  售后管理: 'after',
  轻工单: 'work',
  设备监控平台: 'monitor',
  轻仓储: 'wms',
  在线追溯: 'trace',
  能源管理: 'energy',
  设备维保: 'maint',
  AI设备知识库: 'eqkb',
  图档管理: 'draw',
  ESOP管理: 'esop',
  安全生产AI行为监控: 'safety',
  入场预约: 'visit',
  企业终端安全管理: 'edlp',
  知识库研发辅助: 'rdkb',
  AI排程预测: 'aps',
  AI凭证自动处理: 'voucher',
  AI自动对账: 'recon',
  协同办公: 'oa'
}

// 英文缩写按完整词匹配，避免将 GAMES 等无关编码识别为 MES。
const EXT_RULES = [
  ['work', /\b(?:(?:LITE|LIGHT)?MES(?:LITE|LIGHT)?|(?:LITE|LIGHT)?WORK ?ORDER|(?:LITE|LIGHT) WORK)\b|工单|制造执行|生产执行/],
  ['warehouse', /\b(?:(?:LITE|LIGHT)?WMS|WAREHOUSE|INVENTORY)\b|仓储|仓库|库存/],
  ['quality', /\b(?:QMS|QC|QUALITY)\b|质量|质检|品控/],
  ['aps', /\b(?:APS|SCHEDULING)\b|排程|排产/],
  ['trace', /\b(?:TRACE|TRACEABILITY)\b|追溯/],
  ['maint', /\b(?:MAINT|MAINTENANCE|EAM)\b|维保|设备管理/],
  ['monitor', /\b(?:MONITOR|DASHBOARD)\b|看板|设备监控/],
  ['energy', /\bENERGY\b|能耗|能源管理/]
]

function matchExtension(text) {
  const words = text.toUpperCase().replace(/[\s_-]+/g, ' ')
  return EXT_RULES.find(([, pattern]) => pattern.test(words))?.[0]
}

export function resolveAppMarkKind(appCode, appName) {
  const code = (appCode || '').trim().toUpperCase()
  const name = (appName || '').replace(/\s/g, '')
  if (Object.hasOwn(YANWEI_BY_NAME, name)) return YANWEI_BY_NAME[name]
  if (Object.hasOwn(KIND_BY_CODE, code)) return KIND_BY_CODE[code]

  const external = code.startsWith('EXT_')
  if (external) {
    const byCode = matchExtension(code.slice(4))
    if (byCode) return byCode
  }
  if (external || !code) {
    const byName = matchExtension(appName || '') || matchExtension(name)
    if (byName) return byName
  }
  if (Object.hasOwn(KIND_BY_NAME, name)) return KIND_BY_NAME[name]
  for (const [label, value] of Object.entries(KIND_BY_NAME)) {
    if (name && (name.includes(label) || (!external && label.includes(name)))) return value
  }
  return external ? 'extension' : 'mesh'
}
