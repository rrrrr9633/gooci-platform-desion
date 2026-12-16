import { AsyncLocalStorage } from 'node:async_hooks'
import { mkdtemp, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { LocalAttachmentStore, readRequestImageFile } from '@deepseek-ai/dsh-attachment-local'

/** Native personal storage plus temporary, request-scoped inference images. */
export default class ModelAttachments extends LocalAttachmentStore {
  constructor(ctx, config) { super(ctx, config); this.requests = new AsyncLocalStorage(); ctx.provide('goociModelAttachments', this) }
  async withImages(images, callback) {
    const entries = new Map()
    for (const image of images) {
      if (!image?.ref || typeof image.ref.attachmentId !== 'string' || typeof image.data !== 'string') throw new Error('Invalid inference image')
      const data = Buffer.from(image.data, 'base64')
      if (data.length !== image.ref.bytes) throw new Error('Invalid inference image length')
      entries.set(image.ref.attachmentId, { ref: image.ref, data })
    }
    const cache = entries.size ? await mkdtemp(join(this.ctx.get('goociUser')?.temp ?? process.env.TMPDIR, 'model-images-')) : undefined
    try { return await this.requests.run({ entries, cache }, callback) }
    finally { if (cache) await rm(cache, { recursive: true, force: true }) }
  }
  async readImage(ref, signal) {
    const request = this.requests.getStore()
    if (!request) return super.readImage(ref, signal)
    signal?.throwIfAborted()
    const image = request.entries.get(ref.attachmentId)
    if (!image || JSON.stringify(image.ref) !== JSON.stringify(ref)) throw new Error('Image does not belong to this inference request')
    return image
  }
  imageHostPath(ref) { return this.requests.getStore() ? undefined : super.imageHostPath(ref) }
  fileHostPath(ref) { return this.requests.getStore() ? undefined : super.fileHostPath(ref) }
  async readImageRequest(ref, target, signal) {
    const request = this.requests.getStore()
    if (!request) return super.readImageRequest(ref, target, signal)
    return readRequestImageFile(request.cache, await this.readImage(ref, signal), target, signal)
  }
}
