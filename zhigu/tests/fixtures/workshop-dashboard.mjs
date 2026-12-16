// Reference-image values are deliberately fixture data, never production metrics.
const widget = (id, title, type, datasetId, encoding, layout, appearance = {}) => ({ id, title, component: { type, version: '1' }, datasetId, encoding, layout, appearance })
export const workshopSpec = {
  schemaVersion: 1, type: 'dashboard', title: '车间生产看板', theme: { preset: 'dark' }, layout: { display: 'fixed' },
  presentation: { mode: 'industrial', width: 1920, height: 1080, subtitle: '精益生产　数字制造　高效协同', footnote: '参考图视觉示例 · 以下均为演示数据，非现场生产指标' },
  datasets: ['kpi', 'equipment', 'orders', 'teams', 'alerts', 'trend'].map(id => ({ id, datasetVersionId: 'fixture-' + id })), filters: [], interactions: [], refresh: { intervalSeconds: 120 },
  widgets: [
    widget('output', '今日产量', 'metric', 'kpi', { value: 'output' }, { x: 0, y: 0, w: 5, h: 5 }, { icon: 'chart', unit: '件', trendField: 'change', subtitle: '较昨日', precision: 0 }),
    widget('target', '今日目标', 'metric', 'kpi', { value: 'target' }, { x: 5, y: 0, w: 5, h: 5 }, { icon: 'target', unit: '件', variant: 'progress', progressField: 'output', targetField: 'target', precision: 0 }),
    widget('achievement', '达成率', 'metric', 'kpi', { value: 'achievement' }, { x: 10, y: 0, w: 5, h: 5 }, { variant: 'gauge', unit: '%', max: 100, subtitle: '已完成 1,280 件', precision: 0 }),
    widget('oee', 'OEE', 'metric', 'kpi', { value: 'oee' }, { x: 15, y: 0, w: 4, h: 5 }, { icon: 'gear', unit: '%', subtitle: '可用率 92% · 性能率 85%', precision: 0 }),
    widget('wip', '在制品数量', 'metric', 'kpi', { value: 'wip' }, { x: 19, y: 0, w: 5, h: 5 }, { icon: 'cube', unit: '件', trendField: 'wipChange', subtitle: '较昨日', precision: 0 }),
    widget('equipment', '设备运行状态', 'bar', 'equipment', { x: 'status', y: 'count' }, { x: 0, y: 5, w: 9, h: 6 }, { variant: 'status', unit: '台', icon: 'factory' }),
    widget('quality', '质量统计', 'metric', 'kpi', { value: 'yield' }, { x: 9, y: 5, w: 8, h: 6 }, { variant: 'quality', unit: '%', subtitle: '良品率', icon: 'shield', precision: 1, columns: [{ field: 'defects', label: '不良数' }, { field: 'good', label: '良品（件）' }, { field: 'defectRate', label: '不良率（%）' }, { field: 'output', label: '总数（件）' }, { field: 'defectChange', label: '较昨日（%）' }] }),
    widget('safety', '安全生产', 'metric', 'kpi', { value: 'safeDays' }, { x: 17, y: 5, w: 7, h: 6 }, { variant: 'safety', unit: '天', subtitle: '连续安全天数', icon: 'shield', precision: 0 }),
    widget('orders', '工单进度', 'table', 'orders', {}, { x: 0, y: 11, w: 9, h: 8 }, { icon: 'clipboard', columns: [{ field: 'id', label: '工单号' }, { field: 'product', label: '产品名称' }, { field: 'plan', label: '计划数量', format: 'number' }, { field: 'done', label: '完成数量', format: 'number' }, { field: 'progress', label: '进度', format: 'progress' }] }),
    widget('teams', '班组产量排行', 'ranking', 'teams', { x: 'team', y: 'output' }, { x: 9, y: 11, w: 7, h: 8 }, { icon: 'trophy', unit: '件' }),
    widget('alerts', '安灯告警', 'table', 'alerts', {}, { x: 16, y: 11, w: 8, h: 8 }, { icon: 'alarm', columns: [{ field: 'time', label: '时间' }, { field: 'type', label: '类型' }, { field: 'device', label: '设备 / 工位' }, { field: 'message', label: '内容' }, { field: 'status', label: '状态', format: 'status' }] }),
    widget('trend', '近7日产量趋势', 'area', 'trend', { x: 'date', y: 'output' }, { x: 0, y: 19, w: 24, h: 5 }, { icon: 'chart', unit: '件' }),
  ],
}
const result = (names, rows) => ({ columns: names.map((name, i) => ({ name, type: typeof rows[0]?.[i] === 'number' ? 'decimal' : 'string' })), rows, meta: { fetchedAt: new Date().toISOString(), truncated: false } })
export const workshopData = {
  kpi: result(['output', 'target', 'achievement', 'oee', 'wip', 'change', 'wipChange', 'yield', 'safeDays', 'defects', 'good', 'defectRate', 'defectChange'], [[1280, 1500, 85, 78, 356, 12.5, -6.3, 98.6, 126, 18, 1262, 1.4, -35.7]]),
  equipment: result(['status', 'count'], [['运行', 12], ['停机', 2], ['维护', 1], ['待机', 0]]),
  orders: result(['id', 'product', 'plan', 'done', 'progress'], [['工单A', '电子模块', 1000, 720, 72], ['工单B', '控制器', 800, 384, 48], ['工单C', '电源板', 1200, 1092, 91], ['工单D', '结构件', 600, 600, 100], ['工单E', '传感器', 500, 120, 24]]),
  teams: result(['team', 'output'], [['A组', 520], ['B组', 438], ['C组', 322], ['D组', 286], ['E组', 210]]),
  alerts: result(['time', 'type', 'device', 'message', 'status'], [['14:20', '设备', '3号机台', '设备异常停机', '未处理'], ['13:56', '质量', '5号工位', '进料过高标准', '处理中'], ['11:23', '质量', '2号工位', '物料批次异常', '已处理'], ['10:18', '其他', '1号机台', '气压波动异常', '已处理'], ['09:45', '设备', '4号机台', '需要例行维护', '已处理']]),
  trend: result(['date', 'output'], [['11/09', 980], ['11/10', 1120], ['11/11', 1350], ['11/12', 1260], ['11/13', 1480], ['11/14', 1520], ['11/15', 1280]]),
}
