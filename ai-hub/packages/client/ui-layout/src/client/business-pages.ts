/** Business navigation is independent of Session and panel selection. */
export const MODULES = [
  { id: 'AI_HUB', label: 'AI中台', glyph: '台', purpose: '当你有使用AI无法解决的需求时，可以向我们提出。' },
  { id: 'APP_EQKB', label: 'AI设备知识库', glyph: '知', purpose: '按设备型号查找操作规程、保养要求与常见故障的处理依据。', pending: '设备台账、型号对应的说明书及维修案例。' },
  { id: 'APP_SAFETY', label: '安全生产AI行为监控', glyph: '安', purpose: '复核现场行为告警，确认违规位置、责任区域与处置进展。', pending: '监控点位、告警片段及整改回执。' },
  { id: 'APP_RDKB', label: '知识库研发辅助', glyph: '研', purpose: '在设计评审中查阅技术规范、历史方案和试验结论。', pending: '研发文档版本、设计变更记录及试验报告。' },
  { id: 'APP_APS', label: 'AI排程预测', glyph: '排', purpose: '比较订单交期与可用产能，定位可能延误的工序。', pending: '生产订单、工艺路线、班次和设备产能。' },
  { id: 'APP_VOUCHER', label: 'AI凭证自动处理', glyph: '证', purpose: '核对原始单据与记账科目，将待复核的凭证交给财务人员。', pending: '原始票据、会计科目映射及审核记录。' },
  { id: 'APP_RECON', label: 'AI自动对账', glyph: '账', purpose: '匹配收付款流水与账簿，找出金额、日期或交易对手不符的记录。', pending: '银行流水、往来明细及差异确认结果。' },
] as const

export const PLANT_MANAGEMENT = { id: 'PLANT_MANAGEMENT', label: '自研系统管理', glyph: '研', purpose: '管理自研项目及审核上线。' } as const

export type BusinessModule = typeof MODULES[number] | typeof PLANT_MANAGEMENT

/** The server catalog controls visibility, not authorization. */
export function visibleBusinessModules(allowedModuleIds?: readonly string[]) {
  return allowedModuleIds === undefined ? MODULES : MODULES.filter(item => allowedModuleIds.includes(item.id))
}

/** Old tab links resolve to the same hub without changing the browser history. */
export function readBusinessPage() {
  const id = new URLSearchParams(window.location.search).get('fn')
  const module = id === PLANT_MANAGEMENT.id ? PLANT_MANAGEMENT : MODULES.find(item => item.id === id) ?? MODULES[0]
  return { module }
}
