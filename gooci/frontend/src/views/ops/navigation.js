export const sections = [
  ['概览', ['home', '运营首页']],
  ['租户', ['tenants', '租户列表']],
  ['应用中心', ['versions', '应用与版本'], ['agents', '智能体管理', '智能体 类型 归属 绑定应用 可见角色 状态 调用量']],
  ['定制', ['requests', '定制需求池', '需求号 提出租户 需求内容 提出时间 需求数 状态']],
  ['平台治理', ['audit', '审计日志', '时间 操作人 租户 动作 对象 结果 链哈希'], ['settings', '平台参数', '参数 当前值 说明 参数键'], ['other', '其他']]
]
export const tabs = [['apps', '模块图标'], ['changes', '变更申请'], ['site', '客服电话']]
const wired = new Set(['home', 'tenants', 'versions', 'requests', 'other', 'apps', 'changes', 'site', 'audit', 'settings'])
export const pages = sections.flatMap(([, ...items]) => items).filter((item) => item[2] && !wired.has(item[0]))
