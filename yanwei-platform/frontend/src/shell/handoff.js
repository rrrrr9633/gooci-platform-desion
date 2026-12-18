const KEY = 'yanwei-handoff'

export function handoffToken() {
  try {
    return sessionStorage.getItem(KEY) || ''
  } catch {
    return ''
  }
}

export function captureHandoff() {
  const query = new URLSearchParams(window.location.search)
  const token = query.get('handoff')
  if (!token) return
  try {
    sessionStorage.setItem(KEY, token)
  } catch {
    /* 无存储也还能靠本机演示人 */
  }
  query.delete('handoff')
  const search = query.toString()
  const next = window.location.pathname + (search ? `?${search}` : '') + window.location.hash
  window.history.replaceState(null, '', next)
}
