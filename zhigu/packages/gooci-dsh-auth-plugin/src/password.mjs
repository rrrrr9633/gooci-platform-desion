import { randomBytes, scrypt, timingSafeEqual } from 'node:crypto'
import { promisify } from 'node:util'
import { HttpError } from './http.mjs'

const derive = promisify(scrypt)
const options = { N: 16_384, r: 8, p: 1, maxmem: 64 * 1024 * 1024 }
const dummySalt = 'c056f1738307ad7b79cc2c4fb4c4219d'

export function credentials(body) {
  if (typeof body.username !== 'string' || !/^[a-zA-Z0-9_.@-]{3,64}$/.test(body.username)) throw new HttpError(400, 'INVALID_USERNAME', '账号需为 3–64 位字母、数字或 _.@-。')
  if (typeof body.password !== 'string' || body.password.length < 12 || Buffer.byteLength(body.password) > 128) throw new HttpError(400, 'INVALID_PASSWORD', '密码至少 12 个字符，最多 128 字节。')
  return { username: body.username.toLowerCase(), password: body.password }
}
export async function hashPassword(password) {
  const salt = randomBytes(16).toString('hex')
  const key = await derive(password, salt, 32, options)
  return `scrypt-v1$${salt}$${key.toString('hex')}`
}
export async function verifyPassword(password, encoded) {
  const parts = encoded?.split('$')
  const valid = parts?.length === 3 && parts[0] === 'scrypt-v1' && /^[a-f0-9]{32}$/.test(parts[1]) && /^[a-f0-9]{64}$/.test(parts[2])
  const actual = await derive(password, valid ? parts[1] : dummySalt, 32, options)
  return Boolean(valid && timingSafeEqual(actual, Buffer.from(parts[2], 'hex')))
}
