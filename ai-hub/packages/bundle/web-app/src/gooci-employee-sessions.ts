import { createHash, randomBytes } from 'node:crypto'
import type { CloudLaunchIdentity } from './gooci-cloud-launch.ts'

const SESSION_LIFETIME_MS = 8 * 60 * 60 * 1000
const SESSION_LIMIT = 10_000
const TOKEN = /^[A-Za-z0-9_-]{43}$/

export interface GoociEmployee {
  readonly deploymentId: string
  readonly userId: string
}

type Redeem = (code: string) => Promise<CloudLaunchIdentity>

function digest(token: string): string {
  return createHash('sha256').update(token).digest('base64url')
}

/** Process-local employee login sessions. They identify an employee but never authorize a module or a Harness capability. */
export function createGoociEmployeeSessions(redeem: Redeem, now: () => number = Date.now) {
  const sessions = new Map<string, { employee: GoociEmployee; expiresAt: number }>()
  const bindings = new WeakMap<object, { employee: GoociEmployee; enterpriseId: string; workspaceId: string; expiresAt: number; key: string }>()

  /** Bind only a freshly created server session after the workbench verifies the workspace owner. */
  function bindWorkspace(session: object, token: string | undefined, verified: GoociEmployee & { enterpriseId: string; workspaceId: string }) {
    const login = lookup(token)
    if (!login || !verified.enterpriseId.trim() || !verified.workspaceId.trim()
      || login.session.employee.userId !== verified.userId || login.session.employee.deploymentId !== verified.deploymentId) {
      throw new Error('无法确认会话所属员工')
    }
    const previous = bindings.get(session)
    if (previous && (previous.key !== login.key || previous.enterpriseId !== verified.enterpriseId || previous.workspaceId !== verified.workspaceId)) {
      throw new Error('不允许切换会话归属')
    }
    bindings.set(session, { ...login.session, key: login.key, enterpriseId: verified.enterpriseId, workspaceId: verified.workspaceId })
  }

  function workspaceOwner(session: object, workspaceId: string) {
    const binding = bindings.get(session)
    if (!binding || binding.workspaceId !== workspaceId || binding.expiresAt <= now()
      || sessions.get(binding.key)?.employee !== binding.employee) throw new Error('会话未绑定或员工授权已失效')
    return Object.freeze({ ...binding.employee, enterpriseId: binding.enterpriseId, workspaceId })
  }

  function lookup(token: string | undefined) {
    if (!token || !TOKEN.test(token)) return undefined
    const key = digest(token)
    const session = sessions.get(key)
    if (!session) return undefined
    if (session.expiresAt > now()) return { key, session }
    sessions.delete(key)
    return undefined
  }

  return {
    bindWorkspace,
    workspaceOwner,
    authorizeWorkspace(session: object, workspaceId: string, token: string | undefined) {
      const owner = workspaceOwner(session, workspaceId)
      if (lookup(token)?.key !== bindings.get(session)?.key) throw new Error('当前员工无权访问此会话')
      return owner
    },
    /** Redeem before changing the previous login. Grants are not retained in the session. */
    async establish(code: string, previousToken?: string) {
      const { deploymentId, userId, appCode } = await redeem(code)
      const previous = lookup(previousToken)
      const issuedAt = now()
      if (sessions.size >= SESSION_LIMIT && !previous) {
        for (const [key, session] of sessions) {
          if (session.expiresAt <= issuedAt) sessions.delete(key)
        }
        if (sessions.size >= SESSION_LIMIT) throw new Error('Gooci employee session capacity reached')
      }
      const token = randomBytes(32).toString('base64url')
      const expiresAt = issuedAt + SESSION_LIFETIME_MS
      const employee = Object.freeze({ deploymentId, userId })
      if (previous) sessions.delete(previous.key)
      sessions.set(digest(token), { employee, expiresAt })
      return { token, expiresAt, employee, appCode }
    },
    identify(token: string | undefined): GoociEmployee | undefined {
      return lookup(token)?.session.employee
    },
    /** Unscoped callers cannot act on behalf of an employee. */
    current(): GoociEmployee | undefined {
      return undefined
    },
    revoke(token: string | undefined): void {
      const current = lookup(token)
      if (current) sessions.delete(current.key)
    },
  }
}
