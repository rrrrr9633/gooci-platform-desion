/** UI-only protocol. Authentication and business operations use separate APIs. */
export function createEmbedUiBridge({ clientId, channelId, send }) {
  const version = 1
  const capabilities = ['ui.configure', 'ui.getState', 'sidebar.toggle', 'conversation.show']
  const listeners = new Set(), replies = new Map()
  let state = Object.freeze({ accountVisible: false }), actions, closed = false
  const record = value => value !== null && typeof value === 'object' && !Array.isArray(value)
  const emit = data => { if (!closed) send({ ...data, version, clientId, channelId }) }
  const announce = () => {
    if (actions) emit({ type: 'dsh:ui:ready', capabilities: [...capabilities], state })
  }
  return {
    getSnapshot: () => state,
    subscribe: listener => { listeners.add(listener); return () => listeners.delete(listener) },
    attach(adapter) {
      if (closed) return () => {}
      actions = adapter
      announce()
      return () => { if (actions === adapter) actions = undefined }
    },
    announce,
    close() { closed = true; actions = undefined; listeners.clear(); replies.clear() },
    // The carrier validates event.origin and event.source before calling this.
    receive(data) {
      if (closed || !record(data) || data.type !== 'dsh:ui:request' || data.clientId !== clientId
        || data.channelId !== channelId || typeof data.requestId !== 'string'
        || !/^[A-Za-z0-9_-]{1,128}$/.test(data.requestId)) return
      const respond = result => emit({ type: 'dsh:ui:response', requestId: data.requestId, ...result })
      const error = (code, message) => ({ ok: false, error: { code, message } })
      if (data.version !== version) { respond(error('UNSUPPORTED_VERSION', '不支持的 UI 协议版本')); return }
      if (!actions) { respond(error('NOT_READY', 'AI 助手界面尚未就绪')); return }
      // Bound the wire payload before serializing/caching it. No arbitrary data,
      // selectors, script, credentials or business payloads enter UI commands.
      const params = data.params
      if (!record(params) || Object.keys(params).some(key => key !== 'accountVisible')
        || ('accountVisible' in params && typeof params.accountVisible !== 'boolean')) {
        respond(error('INVALID_PARAMS', 'UI 参数无效')); return
      }
      if (typeof data.method !== 'string' || !capabilities.includes(data.method)) {
        respond(error('UNKNOWN_METHOD', '不支持的 UI 操作')); return
      }
      if (data.method === 'ui.configure' ? Object.keys(params).length !== 1 : Object.keys(params).length !== 0) {
        respond(error('INVALID_PARAMS', 'UI 参数无效')); return
      }
      const signature = JSON.stringify([data.method, params])
      const previous = replies.get(data.requestId)
      if (previous) {
        respond(previous.signature === signature ? previous.result : error('REQUEST_ID_REUSED', '请求 ID 已用于其他操作'))
        return
      }
      let result, changed = false
      try {
        if (data.method === 'ui.configure' && state.accountVisible !== params.accountVisible) {
          state = Object.freeze({ accountVisible: params.accountVisible }); changed = true
          for (const listener of listeners) listener()
        }
        if (data.method === 'sidebar.toggle') actions.toggleSidebar()
        if (data.method === 'conversation.show') actions.showConversation()
        result = { ok: true, result: { ...state } }
      } catch {
        result = error('UI_ACTION_FAILED', 'UI 操作未完成')
      }
      replies.set(data.requestId, { signature, result })
      if (replies.size > 128) replies.delete(replies.keys().next().value)
      respond(result)
      if (changed) emit({ type: 'dsh:ui:event', event: 'state.changed', state })
    },
  }
}
