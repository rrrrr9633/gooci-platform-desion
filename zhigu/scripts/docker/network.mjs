import { networkInterfaces } from 'node:os'
import { isIP } from 'node:net'
import { fileURLToPath } from 'node:url'
import { resolve } from 'node:path'

export function listenHost(value = process.env.DSH_HOST, interfaces = networkInterfaces()) {
  if (value && value !== 'auto') {
    if (!isIP(value) || ['0.0.0.0', '::'].includes(value)) throw new Error('DSH_HOST must be auto or one concrete IP address')
    return value
  }
  const address = Object.values(interfaces).flat().find(row => row.family === 'IPv4' && !row.internal)?.address
  if (!address) throw new Error('No concrete container IPv4 address is available')
  return address
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) console.log(listenHost())
