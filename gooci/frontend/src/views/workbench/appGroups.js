// 仅对当前企业已返回的入口分组；配置模式保留原有可编辑范围。
export function groupWorkbenchApps(apps, aiCodes, editing = false) {
  const basic = { label: '基础工具', apps: [] }
  const ai = { label: 'AI工具', apps: [] }
  const custom = { label: '我的定制', apps: [] }
  const seen = new Set()
  for (const app of apps || []) {
    if (!editing && (app.hideFlag === '1' || app.canLaunch === false)) continue
    if (seen.has(app.appCode)) continue
    seen.add(app.appCode)
    if (app.appKind === 'TENANT') custom.apps.push(app)
    else if (aiCodes.has(app.appCode)) ai.apps.push(app)
    else basic.apps.push(app)
  }
  return [basic, ai, custom].filter((group) => group.apps.length)
}
