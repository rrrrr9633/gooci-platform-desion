import { isReleasedApp } from '../../api/aiRelease.mjs'

// 上线范围以外的入口在展示和配置模式都隐藏，不修改后台返回的开通记录。
export function groupWorkbenchApps(apps, aiCodes, editing = false) {
  const basic = { label: '基础工具', apps: [] }
  const ai = { label: 'AI工具', apps: [] }
  const custom = { label: '我的定制', apps: [] }
  const seen = new Set()
  for (const app of apps || []) {
    if (!isReleasedApp(app.appCode)) continue
    if (!editing && (app.hideFlag === '1' || app.canLaunch === false)) continue
    if (seen.has(app.appCode)) continue
    seen.add(app.appCode)
    if (app.appKind === 'TENANT') custom.apps.push(app)
    else if (aiCodes.has(app.appCode)) ai.apps.push(app)
    else basic.apps.push(app)
  }
  return [basic, ai, custom].filter((group) => group.apps.length)
}
