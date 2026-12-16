import test from 'node:test'
import assert from 'node:assert/strict'
import { createEmbedUiBridge } from '../packages/gooci-dsh-integration-plugin/src/embed-ui.js'

function fixture() {
  const messages = [], calls = []
  const bridge = createEmbedUiBridge({ clientId: 'app', channelId: 'channel', send: data => messages.push(data) })
  const attach = () => bridge.attach({ toggleSidebar: () => calls.push('toggle'), showConversation: () => calls.push('conversation') })
  let id = 0
  const request = (method, params = {}, extra = {}) => {
    bridge.receive({ type: 'dsh:ui:request', version: 1, clientId: 'app', channelId: 'channel', requestId: 'r' + ++id, method, params, ...extra })
    return messages.filter(data => data.type === 'dsh:ui:response').at(-1)
  }
  return { bridge, messages, calls, attach, request }
}

test('embed UI defaults to hidden and announces capabilities only when the adapter is ready', () => {
  const f = fixture()
  assert.deepEqual(f.bridge.getSnapshot(), { accountVisible: false })
  assert.equal(f.messages.length, 0)
  assert.equal(f.request('ui.getState').error.code, 'NOT_READY')
  const detach = f.attach()
  assert.deepEqual(f.messages.at(-1), { type: 'dsh:ui:ready', version: 1, clientId: 'app', channelId: 'channel',
    capabilities: ['ui.configure', 'ui.getState', 'sidebar.toggle', 'conversation.show'], state: { accountVisible: false } })
  detach()
  assert.equal(f.request('sidebar.toggle').error.code, 'NOT_READY')
  assert.deepEqual(f.calls, [])
})

test('configuration updates subscribers and emits only actual state changes', () => {
  const f = fixture(); f.attach()
  let changes = 0
  const unsubscribe = f.bridge.subscribe(() => changes++)
  assert.equal(f.request('ui.configure', { accountVisible: true }).result.accountVisible, true)
  assert.equal(changes, 1)
  assert.equal(f.messages.at(-1).event, 'state.changed')
  assert.equal(f.request('ui.getState').result.accountVisible, true)
  f.request('ui.configure', { accountVisible: true })
  assert.equal(changes, 1)
  unsubscribe(); f.request('ui.configure', { accountVisible: false })
  assert.equal(changes, 1)
})

test('unknown methods, versions and malformed parameters cannot invoke UI actions', () => {
  const f = fixture(); f.attach()
  assert.equal(f.request('sidebar.toggle', {}, { version: 2 }).error.code, 'UNSUPPORTED_VERSION')
  assert.equal(f.request('executeScript').error.code, 'UNKNOWN_METHOD')
  for (const params of [null, [], 'false', { accountVisible: 'false' }, { accountVisible: true, role: 'admin' }, {}]) {
    assert.equal(f.request('ui.configure', params).error.code, 'INVALID_PARAMS')
  }
  assert.equal(f.request('sidebar.toggle', { accountVisible: true }).error.code, 'INVALID_PARAMS')
  assert.equal(f.bridge.getSnapshot().accountVisible, false)
  assert.deepEqual(f.calls, [])
})

test('other apps and document channels are ignored, duplicate commands do not toggle twice', () => {
  const f = fixture(); f.attach()
  const count = f.messages.length
  for (const extra of [{ clientId: 'other' }, { channelId: 'old' }, { requestId: '' }, { type: 'other' }]) f.request('sidebar.toggle', {}, extra)
  assert.equal(f.messages.length, count)
  const first = f.request('sidebar.toggle', {}, { requestId: 'same' })
  assert.deepEqual(f.request('sidebar.toggle', {}, { requestId: 'same' }), first)
  assert.deepEqual(f.calls, ['toggle'])
  assert.equal(f.request('conversation.show', {}, { requestId: 'same' }).error.code, 'REQUEST_ID_REUSED')
  assert.equal(f.request('conversation.show').ok, true)
  assert.deepEqual(f.calls, ['toggle', 'conversation'])
  f.bridge.close()
  const closedCount = f.messages.length
  f.request('sidebar.toggle'); f.attach(); f.bridge.announce()
  assert.equal(f.messages.length, closedCount)
})
