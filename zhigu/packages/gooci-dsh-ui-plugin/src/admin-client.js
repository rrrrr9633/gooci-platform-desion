const dark = matchMedia('(prefers-color-scheme:dark)')
function palette() { document.body.toggleAttribute('data-ds-dark-theme', dark.matches) }
palette(); dark.addEventListener('change', palette)
const $ = id => document.getElementById(id)
let offset = 0, total = 0, busy = false, editing
function signedOut() {
  sessionStorage.clear(); localStorage.clear()
  localStorage.setItem('gooci-auth-change', String(Date.now()))
  location.replace('/login')
}
async function api(path, method = 'GET', body) {
  const response = await fetch(path, { method, headers: body ? { 'content-type': 'application/json' } : {}, ...(body ? { body: JSON.stringify(body) } : {}) })
  if (response.status === 401) { signedOut(); throw Error('请重新登录。') }
  const data = await response.json()
  if (!response.ok) throw Error(data.message || '请求失败，请重试。')
  return data
}
function textCell(row, value, className) {
  const cell = document.createElement('td'); cell.textContent = value
  if (className) cell.className = className
  row.append(cell); return cell
}
async function load() {
  $('page-error').textContent = ''
  const data = await api('/admin/api/users?offset=' + offset)
  total = data.total
  $('users').replaceChildren()
  for (const user of data.items) {
    const row = document.createElement('tr')
    textCell(row, user.username)
    textCell(row, user.organization, 'muted')
    textCell(row, user.role === 'superadmin' ? '超级管理员' : '普通用户')
    textCell(row, user.disabled ? '已停用' : '正常', user.disabled ? 'disabled' : '')
    const actions = textCell(row, '')
    if (user.role === 'superadmin') actions.textContent = '受保护'
    else {
      const group = document.createElement('div'); group.className = 'actions'
      const status = document.createElement('button'); status.className = 'secondary'; status.textContent = user.disabled ? '启用' : '停用'; status.setAttribute('aria-label', status.textContent + ' ' + user.username)
      status.onclick = () => action(async () => { await api('/admin/api/users/' + user.userId + '/disabled', 'POST', { disabled: !user.disabled }); await load() })
      const password = document.createElement('button'); password.className = 'secondary'; password.textContent = '重置密码'; password.setAttribute('aria-label', '重置 ' + user.username + ' 的密码')
      password.onclick = () => openEditor({ kind: 'reset', user })
      group.append(status, password); actions.append(group)
    }
    $('users').append(row)
  }
  $('total').textContent = '共 ' + total + ' 位用户'
  $('page-number').textContent = '第 ' + (offset / 50 + 1) + ' 页'
  $('previous').disabled = offset === 0
  $('next').disabled = offset + 50 >= total
}
async function action(task) {
  if (busy) return
  busy = true
  for (const button of document.querySelectorAll('main button')) button.disabled = true
  try { await task() } catch (error) { $('page-error').textContent = error.message }
  finally {
    busy = false
    for (const button of document.querySelectorAll('main button')) button.disabled = false
    $('previous').disabled = offset === 0; $('next').disabled = offset + 50 >= total
  }
}
function openEditor(value) {
  editing = value
  $('user-form').reset(); $('form-error').textContent = ''
  const create = value.kind === 'create', own = value.kind === 'own'
  $('username-field').hidden = !create
  $('new-username').required = create; $('new-username').disabled = !create
  $('current-field').hidden = !own
  $('current-password').required = own; $('current-password').disabled = !own
  $('dialog-title').textContent = create ? '创建用户' : own ? '修改我的密码' : '重置密码'
  $('dialog-description').textContent = create ? '用户登录后将拥有独立的工作空间。' : own ? '修改后请使用新密码重新登录。' : '为 ' + value.user.username + ' 设置新密码，现有登录将被撤销。'
  $('password-label').textContent = create ? '初始密码' : '新密码'
  $('save').textContent = create ? '创建' : '保存'
  $('editor').showModal()
  $(create ? 'new-username' : own ? 'current-password' : 'new-password').focus()
}
$('create').onclick = () => openEditor({ kind: 'create' })
$('own-password').onclick = () => openEditor({ kind: 'own' })
$('cancel').onclick = () => { $('editor').close(); $('user-form').reset() }
$('editor').addEventListener('close', () => $('user-form').reset())
$('previous').onclick = () => action(async () => { offset = Math.max(0, offset - 50); await load() })
$('next').onclick = () => action(async () => { offset += 50; await load() })
$('logout').onclick = () => action(async () => { await api('/auth/logout', 'POST'); signedOut() })
$('user-form').onsubmit = async event => {
  event.preventDefault()
  if (busy || !$('user-form').reportValidity()) return
  busy = true; $('save').disabled = true; $('cancel').disabled = true; $('form-error').textContent = ''
  try {
    const password = $('new-password').value
    if (editing.kind === 'create') await api('/admin/api/users', 'POST', { username: $('new-username').value, password })
    else if (editing.kind === 'reset') await api('/admin/api/users/' + editing.user.userId + '/password', 'POST', { password })
    else { await api('/auth/password', 'POST', { currentPassword: $('current-password').value, password }); signedOut(); return }
    $('editor').close(); offset = 0; await load()
  } catch (error) { $('form-error').textContent = error.message }
  finally { busy = false; $('save').disabled = false; $('cancel').disabled = false }
}
addEventListener('storage', event => { if (event.key === 'gooci-auth-change') location.replace('/') })
const refresh = setInterval(() => {
  api('/auth/me').catch(error => { $('page-error').textContent = error.message })
}, 30000)
addEventListener('pagehide', () => clearInterval(refresh), { once: true })
load().catch(error => { $('page-error').textContent = error.message })
