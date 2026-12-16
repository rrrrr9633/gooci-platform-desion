import { ModelChannel, ModelChannelError } from './model-channel.mjs'

export const name = 'gooci-administrator-model-host'
export const inject = ['llm', 'agentDefaultModel', 'goociModelAttachments']

/** Reuse the administrator's native adapters and credentials without sharing sessions. */
export function apply(ctx) {
  const channel = ctx.get('goociModelChannel') ?? ModelChannel.inherited()
  ctx.effect(() => () => channel.close())
  channel.serve(async (method, payload, signal, emit) => {
    if (method === 'catalog') {
      const providers = await Promise.all(ctx.llm.listProviders().map(async info => {
        try { return { ...info, models: await ctx.llm.listModels(info.id), retryPolicy: ctx.llm.providerRetryPolicy(info.id) } }
        catch { return { ...info, models: [], unavailable: true } }
      }))
      await emit({ providers, defaultModel: ctx.agentDefaultModel.currentSelection() }); return
    }
    if (method !== 'resolve' && method !== 'stream') throw new ModelChannelError('MODEL_METHOD_FORBIDDEN')
    const options = payload?.options
    if (!options || typeof options.provider !== 'string' || typeof options.model !== 'string') throw new ModelChannelError('INVALID_MODEL_REQUEST')
    const models = await ctx.llm.listModels(options.provider)
    if (!models.some(model => model.id === options.model)) throw new ModelChannelError('MODEL_NOT_AVAILABLE')
    if (method === 'resolve') { await emit(await ctx.llm.resolveModelInfo(options.provider, options.model, signal)); return }
    if (!Array.isArray(options.messages) || !Array.isArray(payload.images)) throw new ModelChannelError('INVALID_MODEL_REQUEST')
    // Admit only the native GenerateOptions fields. No URL, headers, credential
    // operations or file paths can redirect the privileged model service.
    const allowed = ['provider', 'model', 'reasoningEffort', 'messages', 'system', 'tools', 'toolHistory', 'temperature', 'maxTokens', 'stop', 'sessionId', 'purpose']
    if (Object.keys(options).some(key => !allowed.includes(key))) throw new ModelChannelError('INVALID_MODEL_REQUEST')
    await ctx.goociModelAttachments.withImages(payload.images, async () => {
      for await (const chunk of ctx.llm.stream({ ...options, signal })) {
        // Provider diagnostics can contain echoed request headers. Users get
        // a safe failure, while no credential ever crosses this pipe.
        if (chunk.type === 'finish' && chunk.reason.failure) {
          const failure = chunk.reason.failure
          await emit({ ...chunk, reason: { kind: chunk.reason.kind, failure: {
            code: failure.code, message: '模型调用失败，请联系管理员。',
            ...(failure.status === undefined ? {} : { status: failure.status }),
            ...(failure.providerRetryAfterMs === undefined ? {} : { providerRetryAfterMs: failure.providerRetryAfterMs }),
            ...(failure.offloadImages === undefined ? {} : { offloadImages: failure.offloadImages }),
          } } })
        } else await emit(chunk)
      }
    })
  })
}
