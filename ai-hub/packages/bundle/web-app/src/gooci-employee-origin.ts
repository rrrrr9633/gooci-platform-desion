const LOOPBACK = new Set(['127.0.0.1', 'localhost', '::1'])
const DEFAULT_LOCAL_ORIGIN = 'http://127.0.0.1:8888'
const DEFAULT_WORKBENCH_ORIGIN = 'http://127.0.0.1:8080'
const CLOUD_REDEEM_URL = 'https://goocidata.top/api/cloud-launch/redeem'
const CLASSIC_ORIGIN = 'http://127.0.0.1:20004'
const CLASSIC_WORKBENCH = 'http://127.0.0.1:20000'

// The registered pair is a local deployment, not an extra trusted loopback port.
function classicConfigured(env: NodeJS.ProcessEnv): boolean {
  return env.GOOCI_DELIVERY_EDITION === 'local'
    && env.GOOCI_LOCAL_HARNESS_ORIGIN === CLASSIC_ORIGIN
    && env.GOOCI_LOCAL_WORKBENCH_ORIGIN === CLASSIC_WORKBENCH
}

/** Employee site origin: customer HTTPS, or a configured local HTTP site. */
export function goociEmployeeOrigin(value: string, env: NodeJS.ProcessEnv = process.env): URL {
  const origin = new URL(value)
  if (value !== origin.origin) throw new Error('Invalid Gooci employee origin')
  if (origin.protocol === 'https:') {
    if (loopbackHost(origin.hostname)) throw new Error('Invalid Gooci employee origin')
    return origin
  }
  if (value === CLASSIC_ORIGIN && classicConfigured(env)) return origin
  if (origin.protocol === 'http:' && (origin.port === '8888' || origin.port === '20009') && loopbackHost(origin.hostname)) return origin
  throw new Error('Invalid Gooci employee origin')
}

export function goociLocalHttpOrigin(value: string): URL {
  const origin = new URL(value)
  if (value !== origin.origin || origin.protocol !== 'http:' || !loopbackHost(origin.hostname)) {
    throw new Error('Invalid Gooci local redeem origin')
  }
  return origin
}

export function goociRedeemUrl(employeeOrigin: string, redeemOrigin = process.env.GOOCI_LOCAL_WORKBENCH_ORIGIN): string {
  return goociLaunchUrl(employeeOrigin, 'redeem', redeemOrigin)
}

export function goociAccessUrl(employeeOrigin: string, redeemOrigin = process.env.GOOCI_LOCAL_WORKBENCH_ORIGIN): string {
  return goociLaunchUrl(employeeOrigin, 'access', redeemOrigin)
}

export function goociImplantUrl(employeeOrigin: string, redeemOrigin = process.env.GOOCI_LOCAL_WORKBENCH_ORIGIN): string {
  return goociLaunchUrl(employeeOrigin, 'implant', redeemOrigin)
}

export function goociOfflineUrl(employeeOrigin: string, redeemOrigin = process.env.GOOCI_LOCAL_WORKBENCH_ORIGIN): string {
  return goociLaunchUrl(employeeOrigin, 'offline', redeemOrigin)
}

function goociLaunchUrl(employeeOrigin: string, method: 'redeem' | 'access' | 'implant' | 'offline', redeemOrigin: string | undefined): string {
  if (goociEmployeeOrigin(employeeOrigin).protocol === 'https:') {
    if (method === 'redeem') return CLOUD_REDEEM_URL
    return `https://goocidata.top/api/cloud-launch/${method}`
  }
  if (employeeOrigin === CLASSIC_ORIGIN && redeemOrigin !== CLASSIC_WORKBENCH) {
    throw new Error('Invalid classic workbench origin')
  }
  return `${goociLocalHttpOrigin(redeemOrigin || DEFAULT_WORKBENCH_ORIGIN).origin}/api/cloud-launch/${method}`
}

export function goociLocalEmployeeOrigin(env: NodeJS.ProcessEnv = process.env): string | undefined {
  if (env.GOOCI_DELIVERY_EDITION === 'local') {
    return goociEmployeeOrigin(env.GOOCI_LOCAL_HARNESS_ORIGIN || DEFAULT_LOCAL_ORIGIN, env).origin
  }
  const configured = env.GOOCI_EMPLOYEE_PUBLIC_ORIGIN
  return configured === undefined ? undefined : goociEmployeeOrigin(configured, env).origin
}

/** Check the actual listener before mounting any employee routes or static UI. */
export function isClassicListener(origin: string | undefined, host: string, port: number): boolean {
  if (port !== 20004 && origin !== CLASSIC_ORIGIN) return false
  if (origin !== CLASSIC_ORIGIN || host !== '127.0.0.1' || port !== 20004 || !classicConfigured(process.env)) {
    throw new Error('Classic AI requires its registered local origin, listener and workbench')
  }
  return true
}

function loopbackHost(host: string): boolean {
  return LOOPBACK.has(host.toLowerCase())
}

function privateIpv4(host: string): boolean {
  const parts = host.split('.')
  if (parts.length !== 4 || parts.some(part => part.length > 1 && part.startsWith('0'))) return false
  const oct = parts.map(part => Number(part))
  const a = oct[0]
  const b = oct[1]
  if (oct.some(n => !Number.isInteger(n) || n < 0 || n > 255) || a === undefined || b === undefined) return false
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
}

export function goociLanHttpsHost(host: string): boolean {
  return privateIpv4(host.toLowerCase())
}
