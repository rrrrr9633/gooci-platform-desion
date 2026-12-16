export const titles = ['基础工具', 'AI 工具', '个人自研', '企业自研']
export const reviewText = { PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回' }

export function sourceOf(tool, aiCodes) {
  if (tool.personal) return titles[2]
  if (tool.authorId || tool.appKind === 'TENANT') return titles[3]
  return aiCodes.has(tool.appCode) ? titles[1] : titles[0]
}

// 工具服务提供授权与归属，旧工作台目录提供来源和已配置的启动方式。
export function catalog(tools, apps, aiCodes) {
  const entries = new Map(apps.map(a => [a.appCode, a]))
  return tools.map(t => {
    const app = { ...entries.get(t.appCode), ...t }
    return { ...app, source: sourceOf(app, aiCodes) }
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
  return titles.map(label => ({ label, apps: rows.filter(t => t.source === label) })).filter(g => g.apps.length)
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
