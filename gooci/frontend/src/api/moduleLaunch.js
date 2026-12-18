import { ElMessage } from 'element-plus'
import http from './http'
import { isReleasedApp } from './aiRelease.mjs'

export const AI_CODES = new Set(['AI_ZHIGU', 'AI_HUB', 'APP_EQKB', 'APP_SAFETY', 'APP_RDKB', 'APP_APS', 'APP_VOUCHER', 'APP_RECON'])
export const YANWEI_CODES = new Set(['EXT_YANWEI_ARCHIVE', 'EXT_YANWEI_QUALITY', 'EXT_YANWEI_ORDER', 'EXT_YANWEI_REPORT'])
export const YANWEI_ENTRY = {
  EXT_YANWEI_ARCHIVE: 'draw',
  EXT_YANWEI_QUALITY: 'qc',
  EXT_YANWEI_ORDER: 'order',
  EXT_YANWEI_REPORT: 'report'
}

function openHref(href, replace) {
  if (replace) {
    window.location.replace(href)
    return true
  }
  const tab = window.open('about:blank', '_blank')
  if (!tab) {
    ElMessage.warning('浏览器拦截了新页面，请允许此站点弹出窗口')
    return false
  }
  tab.opener = null
  tab.location.replace(href)
  return true
}

async function rememberHubActor() {
  try {
    await http.post('/console/ai/enter')
  } catch {
    /* 没记下人时延伟走演示人，不挡打开中台 */
  }
}

export async function openAiLaunch(appCode, replace = false, fallbackUrl = '') {
  if (!isReleasedApp(appCode)) {
    ElMessage.warning('该应用暂未开放')
    return false
  }
  const zhigu = appCode === 'AI_ZHIGU'
  const builtin = zhigu || appCode === 'AI_HUB'
  const tab = replace ? null : window.open('about:blank', '_blank')
  if (!replace && !tab) {
    ElMessage.warning('浏览器拦截了新页面，请允许此站点弹出窗口')
    return false
  }
  if (tab) tab.opener = null
  try {
    if (!zhigu) await rememberHubActor()
    const launch = await http.post('/cloud-launch/issue', { appCode })
    const target = new URL('/gooci/enter', launch.publicOrigin)
    if (builtin && (!/^[A-Za-z0-9_-]{43}$/.test(launch.code) ||
      ![target.origin, target.origin + '/'].includes(launch.publicOrigin) ||
      !(target.protocol === 'https:' || (target.protocol === 'http:' && loopbackHost(target.hostname))))) {
      throw new Error('AI 登录入口配置无效')
    }
    target.searchParams.set('code', launch.code)
    if (!builtin) target.searchParams.set('fn', appCode)
    if (tab) tab.location.replace(target.href)
    else window.location.replace(target.href)
    return true
  } catch (error) {
    if (tab) tab.close()
    if (builtin) {
      if (error?.response?.status === 503 || error?.status === 503) {
        ElMessage.warning(`${zhigu ? '智谷 AI' : 'GOOCI AI 中台'}尚未完成部署，请联系运营人员核对服务地址和企业绑定。`)
        return false
      }
      throw error
    }
    if (fallbackUrl && openPublicModule(fallbackUrl, appCode, replace)) {
      return true
    }
    throw error
  }
}

export function openPublicModule(url, fn = '', replace = false) {
  if (!url) {
    ElMessage.warning('当前环境中的此模块没有可用入口。')
    return false
  }
  let target
  try {
    target = new URL(url)
  } catch {
    ElMessage.error('模块入口配置无效')
    return false
  }
  const localHttp = target.protocol === 'http:' && ['localhost', '127.0.0.1', '::1'].includes(target.hostname)
  if ((!localHttp && target.protocol !== 'https:') || target.username || target.password) {
    ElMessage.error('模块入口必须是本机 http 或公网 HTTPS')
    return false
  }
  if (fn) target.searchParams.set('fn', fn)
  return openHref(target.href, replace)
}

export async function openYanweiLaunch(appCode, replace = false, handlePath = '') {
  const entry = YANWEI_ENTRY[appCode]
  if (!entry) {
    ElMessage.warning('延伟入口未配置')
    return false
  }
  const tab = replace ? null : window.open('about:blank', '_blank')
  if (!replace && !tab) {
    ElMessage.warning('浏览器拦截了新页面，请允许此站点弹出窗口')
    return false
  }
  if (tab) tab.opener = null
  try {
    const launch = await http.post('/module-handoff/issue', { appCode })
    const issued = new URL(launch.href)
    const ticket = issued.searchParams.get('handoff')
    if (!ticket) throw new Error('缺少跳转票')
    const path = yanweiHandlePath(handlePath)
    const target = yanweiTarget(issued, path)
    target.searchParams.set('entry', entry)
    target.searchParams.set('handoff', ticket)
    if (tab) tab.location.replace(target.href)
    else window.location.replace(target.href)
    return true
  } catch {
    if (tab) tab.close()
    ElMessage.error('无法打开延伟模块，请稍后重试')
    return false
  }
}

function loopbackHost(hostname) {
  return hostname === 'localhost' || hostname === '127.0.0.1' || hostname === '::1'
}

function yanweiHandlePath(handlePath) {
  if (!handlePath) return '/'
  let path = String(handlePath).trim()
  if (!path.startsWith('/')) path = '/' + path
  if (path.startsWith('//') || path.includes('..')) return '/'
  return path
}

/** 本机工作台走签发的延伟口；公网域名走人同域 /yanwei。 */
function yanweiTarget(issued, path) {
  const target = loopbackHost(window.location.hostname)
    ? issued
    : new URL('/yanwei/', window.location.origin)
  if (path === '/') {
    if (!loopbackHost(window.location.hostname)) target.pathname = '/yanwei/'
    return target
  }
  const raw = target.pathname.replace(/\/+$/, '')
  const root = raw.endsWith('/yanwei') ? '/yanwei' : ''
  target.pathname = root + path
  return target
}

/** 工作台待办「处理」：有模块编码就签发跳转；本页路径仍走路由。 */
export async function openTodoHandle(row, push) {
  if (!row?.handlePath) {
    ElMessage.info('处理页尚未接入')
    return false
  }
  if (row.appCode && YANWEI_CODES.has(row.appCode)) {
    return openYanweiLaunch(row.appCode, false, row.handlePath)
  }
  if (typeof push === 'function' && row.handlePath.startsWith('/') && !row.handlePath.startsWith('//')) {
    push(row.handlePath)
    return true
  }
  return openHref(row.handlePath, false)
}

export async function openWorkbenchApp(app, replace = false) {
  if (app.canLaunch === false) {
    ElMessage.warning('当前账号没有该模块的访问权限')
    return false
  }
  if (AI_CODES.has(app.appCode)) {
    try {
      return await openAiLaunch(app.appCode, replace, app.publicUrl)
    } catch {
      return false
    }
  }
  if (YANWEI_CODES.has(app.appCode)) {
    return openYanweiLaunch(app.appCode, replace)
  }
  if (typeof app.publicUrl === 'string' && app.publicUrl.startsWith('http://127.0.0.1:20009/gooci/local-pilot/')) {
    const id = '[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}'
    const marker = new RegExp(`^http://127\\.0\\.0\\.1:20009/gooci/local-pilot/(${id})/$`).exec(app.publicUrl)
    if (!marker || app.appKind !== 'TENANT' || app.canLaunch !== true || !/^EXT_[A-Z0-9_]{1,32}$/.test(app.appCode)) return false
    const tab = replace ? window : window.open('about:blank', '_blank')
    if (!tab) { ElMessage.warning('请允许工作台打开新窗口'); return false }
    if (!replace) tab.opener = null
    try {
      const href = await http.post('/cloud-launch/pilot', { appCode: app.appCode, projectId: marker[1] }, { timeout: 15000 })
      if (typeof href !== 'string' || !new RegExp(`^http://${id}\\.localhost:[1-9][0-9]{4}/#${id}$`).test(href)
          || Number(new URL(href).port) < 49152 || tab.closed) throw new Error('试点响应不可用')
      const link = tab.document.createElement('a')
      link.href = href
      link.rel = 'noreferrer noopener'
      link.referrerPolicy = 'no-referrer'
      link.target = '_self'
      link.click()
      return true
    } catch {
      if (!replace) tab.close()
      ElMessage.error('试点暂不可用，请稍后再试')
      return false
    }
  }
  return openPublicModule(app.publicUrl, '', replace)
}
