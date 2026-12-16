import { HttpError } from './http.mjs'

const app = 'AI_ZHIGU'
const denied = () => new HttpError(403, 'WORKBENCH_DENIED', '智谷登录未获授权或员工未绑定。')
const missing = () => new HttpError(503, 'WORKBENCH_UNAVAILABLE', '智谷登录未配置或认证服务不可用。')
const validId = value => typeof value === 'string' && value.length > 0 && value.length <= 128 && value.trim() === value

function origin(value) {
  const url = new URL(value)
  const local = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)
  if (url.origin !== value || !(url.protocol === 'https:' || (local && url.protocol === 'http:'))) throw missing()
  return url.origin
}

// One deployment serves one enterprise and one existing tenant. Bindings are
// supplied by the operator, never inferred from a username or browser input.
function settings(env, ownOrigin) {
  try {
    const source = origin(env.GOOCI_ZHIGU_WORKBENCH_ORIGIN)
    const target = origin(env.GOOCI_ZHIGU_PUBLIC_ORIGIN)
    const deploymentId = env.GOOCI_ZHIGU_DEPLOYMENT_ID
    const enterpriseId = env.GOOCI_ZHIGU_ENTERPRISE_ID
    const tenantId = env.GOOCI_ZHIGU_TENANT_ID
    const credential = env.GOOCI_ZHIGU_DEPLOYMENT_CREDENTIAL
    const bindings = JSON.parse(env.GOOCI_ZHIGU_EMPLOYEE_BINDINGS)
    if (source === target || target !== ownOrigin || !validId(tenantId) || !validId(enterpriseId) ||
        !/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(deploymentId) ||
        typeof credential !== 'string' || !credential.trim() || credential.length > 256 ||
        !Array.isArray(bindings) || !bindings.length) throw missing()
    const users = new Map()
    const members = new Set()
    for (const row of bindings) {
      if (row.enterpriseId !== enterpriseId || row.tenantId !== tenantId || !validId(row.employeeId) ||
          !validId(row.userId) || users.has(row.employeeId) || members.has(row.userId)) throw missing()
      users.set(row.employeeId, row.userId)
      members.add(row.userId)
    }
    return { source, deploymentId, enterpriseId, credential, tenantId, users }
  } catch { throw missing() }
}

function verifyNavigation(headers, source) {
  if (headers.origin && headers.origin !== source) throw denied()
  if (headers['sec-fetch-mode'] && headers['sec-fetch-mode'] !== 'navigate') throw denied()
  if (headers['sec-fetch-dest'] && headers['sec-fetch-dest'] !== 'document') throw denied()
  try {
    if (new URL(headers.referer).origin !== source) throw denied()
  } catch { throw denied() }
}

async function post(config, operation, fields, transport) {
  const { source, deploymentId, credential, enterpriseId } = config
  let envelope
  try {
    const result = await transport(`${source}/api/cloud-launch/${operation}`, {
      method: 'POST', redirect: 'error', credentials: 'omit', cache: 'no-store', signal: AbortSignal.timeout(5000),
      headers: { 'Content-Type': 'application/json', 'X-Gooci-Deployment-Credential': credential },
      body: JSON.stringify({ deploymentId, ...fields })
    })
    if (result.status === 401 || result.status === 403) throw denied()
    if (result.status !== 200) throw missing()
    envelope = await result.json()
  } catch (error) {
    if (error instanceof HttpError) throw error
    throw missing()
  }
  const data = envelope?.data
  if (envelope?.code !== 0 || data?.enterpriseId !== enterpriseId || data.deploymentId !== deploymentId ||
      !validId(data.userId) || !Array.isArray(data.modules) || data.modules.length !== 1 || data.modules[0] !== app) throw denied()
  return data
}

export async function enter(auth, request, response, url, env = process.env, transport = fetch) {
  const config = settings(env, auth.origin)
  verifyNavigation(request.headers, config.source)
  const code = url.searchParams.get('code')
  if (url.searchParams.size !== 1 || !/^[A-Za-z0-9_-]{43}$/.test(code)) throw denied()
  const identity = await post(config, 'redeem', { code }, transport)
  if (identity.appCode !== app) throw denied()
  const userId = config.users.get(identity.userId)
  if (!userId) throw denied()
  const access = await post(config, 'access', { userId: identity.userId }, transport)
  if (access.userId !== identity.userId) throw denied()
  const principal = await auth.store.getPrincipal(userId, config.tenantId)
  if (principal?.userId !== userId || principal.tenantId !== config.tenantId || principal.integration ||
      principal.role === 'superadmin' || principal.disabled) throw denied()
  // A normal session supports tenant switching. Do not grant a session that
  // could leave the bound tenant via the existing switch endpoint.
  const tenants = await auth.store.listTenants(userId)
  if (tenants.length !== 1 || tenants[0].tenantId !== config.tenantId) throw denied()
  await auth.issueSession(principal, response)
  response.writeHead(303, { location: '/' })
  response.end()
}
