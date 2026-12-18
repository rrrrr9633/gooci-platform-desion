import { isReleasedApp } from '../../api/aiRelease.mjs'

export const titles = ['基础工具', 'AI 工具', '个人自研', '企业自研']
export const reviewText = { PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回' }

// 展示分组独立于经典版的启动路由，智谷不走经典版入口。
const aiProducts = new Map([['AI_ZHIGU', '智谷 AI'], ['AI_HUB', 'GOOCI AI 中台']])

export function sourceOf(tool, aiCodes) {
  if (tool.personal) return titles[2]
  if (tool.authorId || tool.appKind === 'TENANT') return titles[3]
  return aiProducts.has(tool.appCode) || aiCodes.has(tool.appCode) ? titles[1] : titles[0]
}

// 工具服务提供授权与归属，旧工作台目录提供来源和已配置的启动方式。
export function catalog(tools, apps, aiCodes) {
  const entries = new Map(apps.map(a => [a.appCode, a]))
  return tools.filter(t => isReleasedApp(t.appCode)).map(t => {
    const app = { ...entries.get(t.appCode), ...t }
    const source = sourceOf(app, aiCodes)
    if (source === titles[1] && aiProducts.has(t.appCode)) {
      app.appName = aiProducts.get(t.appCode)
      // 工具列表决定可见范围，工作台目录提供启动状态。
      app.online = t.online === true
    }
    return { ...app, source }
  })
}

export function homeGroups(tools, apps, reviews, aiCodes) {
  const seen = new Set()
  const rows = catalog(tools, apps, aiCodes).filter(t => {
    if (!t.online || t.canLaunch !== true || t.hideFlag === '1' || seen.has(t.appCode)) return false
    seen.add(t.appCode)
    if (t.personal) {
      const history = reviews.filter(r => r.projectId === t.id)
      t.review = history.find(r => r.status === 'PENDING') || history[0]
    }
    return true
  })
  const order = [...aiProducts.keys()]
  const rank = app => aiProducts.has(app.appCode) ? order.indexOf(app.appCode) : order.length
  return titles.map(label => {
    const apps = rows.filter(t => t.source === label)
    if (label === titles[1]) apps.sort((a, b) => rank(a) - rank(b))
    return { label, apps }
  }).filter(g => g.apps.length)
}

export function filterCatalog(rows, source, keyword) {
  const key = keyword.trim().toLowerCase()
  return rows.filter(row => !row.personal && (!source || row.source === source) &&
    `${row.appName} ${row.appCode}`.toLowerCase().includes(key))
}

export function menuFor(profile) {
  const admin = profile?.roleName === '企业管理员'
  return (profile?.menus || []).map(root => {
    const children = (root.children || []).flatMap(child => {
      const path = child.routePath || ''
      if (path.endsWith('/biz/custom-request') || child.menuName === '提出定制需求') {
        return admin ? [{ ...child, menuName: '公司自研系统管理', routePath: '/workbench/biz/custom-request' }] : []
      }
      if (!admin && path.endsWith('/perm/app-auth')) return []
      return [child]
    })
    return { ...root, children }
  }).filter((root, i) => root.children.length || !profile.menus[i].children?.length)
}
