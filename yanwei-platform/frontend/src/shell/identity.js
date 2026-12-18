import { reactive } from 'vue'
import http from '../api/http'
import { captureHandoff } from './handoff'

/** 身份由 /me 确认，加载期间不预设演示账号或权限。 */
export const identity = reactive({
  id: '',
  name: '',
  code: '',
  title: '',
  roles: [],
  entries: [],
  admin: false,
  can: (action) => allow(identity, action)
})

function allow(actor, action) {
  if (actor.admin) return true
  if (!action) return true
  if (action === 'actors') return false
  return (actor.entries || []).includes(action)
}

export async function loadActor(isCurrent = () => true) {
  captureHandoff()
  const me = await http.get('/me')
  if (!isCurrent()) return
  if (!me || typeof me !== 'object' || Array.isArray(me)) throw new Error('身份加载失败')
  identity.id = me.goociUid || me.id || ''
  identity.name = me.name || '未命名'
  identity.code = me.goociUid || identity.id
  identity.title = me.title || ''
  identity.roles = me.roles || []
  identity.entries = me.entries || []
  identity.admin = me.admin === true
  return identity
}
