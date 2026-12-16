import { randomUUID } from 'node:crypto'
import { credentials, hashPassword } from './password.mjs'

/** Password is read at boot, never serialized into Cordis configuration. */
export async function bootstrapAdmin(store, { username = 'admin', password } = {}) {
  if (await store.getSuperAdmin()) return false
  if (!password) throw new Error('首次启动必须设置 GOOCI_ADMIN_PASSWORD，以初始化超级管理员（默认账号 admin）。')
  const login = credentials({ username, password })
  const now = Date.now()
  return store.bootstrapAdmin({
    user: { id: randomUUID(), username: login.username, passwordHash: await hashPassword(login.password), disabled: false, createdAt: now },
    tenant: { id: randomUUID(), name: '系统管理', createdAt: now },
  })
}
