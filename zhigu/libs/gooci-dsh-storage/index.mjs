/** Provider-neutral error; HTTP and services never inspect SQLite error codes. */
export class StoreConflict extends Error {
  constructor(message = 'Record already exists') { super(message); this.name = 'StoreConflict' }
}

export class StoreProtected extends Error {
  constructor() { super('The superadmin account is protected'); this.name = 'StoreProtected' }
}

/** Safe authorization failure shared by persistence providers and feature APIs. */
export class StoreAccessError extends Error {
  constructor(code, message, status = 403) { super(message); this.name = 'StoreAccessError'; this.code = code; this.status = status }
}

/** Verify the provider's declared version before any auth endpoint becomes available. */
export function requireStore(store) {
  if (store?.version !== 8 || !store.integrations) throw new Error('A Gooci persistence provider implementing version 8 is required')
  for (const method of ['list', 'get', 'credential', 'secret', 'save', 'ticket', 'exchange', 'session', 'active', 'revoke', 'status']) {
    if (typeof store.integrations[method] !== 'function') throw new Error(`Persistence provider is missing integrations.${method}`)
  }
  for (const method of ['bootstrapAdmin', 'getSuperAdmin', 'listUsers', 'updateUser', 'changePassword', 'createAccount', 'getUser', 'findUser', 'listLoginTenants', 'getPrincipal', 'putSession', 'getSession', 'deleteSession', 'deleteExpiredSessions', 'consumeLoginAttempt', 'clearLoginAttempts', 'listTenants', 'mcpAccess', 'rbacRead', 'rbacWrite', 'accessSnapshot', 'setPreferredSolution', 'bindNativeSession', 'nativeSessionBinding', 'appendAudit', 'close']) {
    if (typeof store[method] !== 'function') throw new Error(`Persistence provider is missing ${method}`)
  }
  return store
}
