/** Public failure with a safe message; unexpected errors are never echoed. */
export class HttpError extends Error {
  constructor(status, code, message) { super(message); this.status = status; this.code = code }
}
export function json(response, status, body, headers = {}) {
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', ...headers })
  response.end(JSON.stringify(body))
}
export function html(response, content) {
  response.writeHead(200, { 'content-type': 'text/html; charset=utf-8' }); response.end(content)
}
export async function readJson(request, limit = 1_100_000) {
  if (request.headers['content-type']?.split(';')[0].trim() !== 'application/json') throw new HttpError(415, 'JSON_REQUIRED', '请使用 JSON 请求。')
  const chunks = []
  let size = 0
  for await (const chunk of request) {
    size += chunk.length
    if (size > limit) throw new HttpError(413, 'BODY_TOO_LARGE', '请求内容过大。')
    chunks.push(chunk)
  }
  let value
  try { value = JSON.parse(Buffer.concat(chunks).toString('utf8')) }
  catch (error) { throw new HttpError(400, 'INVALID_JSON', '请求内容不是有效 JSON。') }
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new HttpError(400, 'INVALID_BODY', '请求需要是一个对象。')
  return value
}
export function onlyKeys(value, keys) {
  if (Object.keys(value).some(key => !keys.includes(key))) throw new HttpError(400, 'INVALID_FIELD', '请求包含不支持的字段。')
}
export function positiveInteger(value, fallback, label, maximum = Number.MAX_SAFE_INTEGER) {
  const result = value ?? fallback
  if (!Number.isSafeInteger(result) || result < 1 || result > maximum) throw new Error(`Invalid ${label}`)
  return result
}
