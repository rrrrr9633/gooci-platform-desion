import http from 'node:http'
import { listenHost } from './gooci-network.mjs'

// The browser's public Host is required even when probing the internal loopback.
const publicOrigin = new URL(process.env.GOOCI_PUBLIC_ORIGIN)
const request = http.get({
  hostname: listenHost(), port: Number(process.env.DSH_PORT ?? 3080),
  path: '/auth/login-tenants', headers: { host: publicOrigin.host }, timeout: 3000,
}, response => {
  let body = ''
  response.setEncoding('utf8')
  response.on('data', chunk => { body += chunk; if (body.length > 1024 * 1024) request.destroy(new Error('Unexpected health response')) })
  response.on('end', () => {
    try {
      if (response.statusCode !== 200 || !Array.isArray(JSON.parse(body).items)) throw new Error('Not ready')
    } catch { process.exitCode = 1 }
  })
})
request.on('timeout', () => request.destroy(new Error('Health request timed out')))
request.on('error', () => { process.exitCode = 1 })
