import { Service } from '@deepseek-ai/cordis'
import { LlmAdapter } from '@deepseek-ai/dsh-llm'
import { LocalCredentialProvider } from '@deepseek-ai/dsh-credentials-local'
import { join } from 'node:path'
import { ModelChannel } from './model-channel.mjs'

/** A credential service that never reads a user's old file or exposes shared keys. */
class ManagedCredentials extends LocalCredentialProvider {
  constructor(ctx) { super(ctx, { path: join(ctx.get('goociUser')?.home ?? process.env.DSH_HOME, '.transport-credentials.yaml') }) }
  resolve() { return Promise.resolve(undefined) }
  describe() { return Promise.resolve({ configured: false, writable: false }) }
  readRecord(key) { return key === 'client-connection/browser-session' ? super.readRecord(key) : Promise.resolve(undefined) }
  describeRecord(key) { return key === 'client-connection/browser-session' ? super.describeRecord(key) : Promise.resolve({ configured: false, writable: false }) }
  async listRecords() { return (await super.listRecords()).filter(row => row.key === 'client-connection/browser-session') }
  set() { throw new Error('模型和 API Key 由超级管理员统一维护。') }
  unset() { return this.set() }
  modifyRecord(key, mutate) { return key === 'client-connection/browser-session' ? super.modifyRecord(key, mutate) : this.set() }
  deleteRecord(key) { return key === 'client-connection/browser-session' ? super.deleteRecord(key) : this.set() }
}

class ManagedDefaultModel extends Service {
  constructor(ctx, adapter) { super(ctx, 'agentDefaultModel'); this.adapter = adapter }
  currentSelection() { return { ...this.adapter.catalog.defaultModel } }
  // Native session/model-selected remains durable and personal. Selecting a
  // session model must not change the administrator's deployment default.
  async saveSelection() {}
}

class SharedModelAdapter extends LlmAdapter {
  constructor(ctx, channel) { super(); this.ctx = ctx; this.channel = channel }
  providerInfo(provider) { const row = this.catalog.providers.find(row => row.id === provider); return { id: provider, name: row?.name ?? provider } }
  providerRetryPolicy(provider) { return this.catalog.providers.find(row => row.id === provider)?.retryPolicy }
  async refresh(signal) {
    if (this.refreshing) return this.refreshing
    const task = this.channel.request('catalog', {}, signal).then(catalog => {
      const changed = JSON.stringify(catalog) !== JSON.stringify(this.catalog)
      this.catalog = catalog
      if (this.registration && changed) this.registration.replace(catalog.providers.map(row => row.id))
      return catalog
    })
    this.refreshing = task
    try { return await task } finally { this.refreshing = undefined }
  }
  async listModels(provider) { return (await this.refresh()).providers.find(row => row.id === provider)?.models ?? [] }
  resolveModel(provider, model, signal) { return this.channel.request('resolve', { options: { provider, model } }, signal) }
  async * stream(options) {
    const { signal, ...request } = options
    const refs = new Map()
    const visit = value => {
      if (!value || typeof value !== 'object') return
      if (value.type === 'image' && value.attachment && !value.offloaded) refs.set(value.attachment.attachmentId, value.attachment)
      for (const child of Object.values(value)) if (typeof child === 'object') visit(child)
    }
    visit(request.messages)
    const images = await Promise.all([...refs.values()].map(async ref => {
      const image = await this.ctx.attachments.readImage(ref, signal)
      return { ref, data: Buffer.from(image.data).toString('base64') }
    }))
    const agent = request.sessionId && this.ctx.get('agents')?.get(request.sessionId)
    const versionId = agent && this.ctx.get('goociAccess')?.versionFor(agent)
    yield * this.channel.values('stream', { options: request, images, ...(versionId ? { versionId } : {}) }, signal)
  }
}

export const name = 'gooci-managed-model-client'
export const inject = ['llm', 'attachments']
export async function apply(ctx, config = {}) {
  const channel = ctx.get('goociModelChannel') ?? ModelChannel.inherited(), adapter = new SharedModelAdapter(ctx, channel)
  ctx.effect(() => () => channel.close())
  await adapter.refresh()
  adapter.registration = ctx.llm.registerAdapter(adapter.catalog.providers.map(row => row.id), adapter)
  ctx.effect(() => () => adapter.registration())
  new ManagedCredentials(ctx)
  new ManagedDefaultModel(ctx, adapter)
  // Preserve both halves of the native Session Controller. The supported
  // admission waterfall refreshes defaults before any browser RPC executes.
  ctx.on('connection/request', async (_request, _response, next) => {
    await adapter.refresh()
    await next()
  })
  const interval = config.refreshIntervalMs ?? 1500
  if (!Number.isSafeInteger(interval) || interval < 100) throw new Error('Invalid model refresh interval')
  ctx.effect(() => {
    const timer = setInterval(() => { adapter.refresh().catch(() => { /* The next explicit model operation reports broker failures. */ }) }, interval)
    return () => clearInterval(timer)
  })
}
