import { randomUUID } from 'node:crypto'
import { StringDecoder } from 'node:string_decoder'
import { Socket } from 'node:net'

export class ModelChannelError extends Error {
  constructor(code, message = '模型服务暂不可用，请联系管理员。') { super(message); this.code = code }
}

/** Private duplex pipe; only model metadata and inference cross this channel. */
export class ModelChannel {
  constructor(socket, { maxBytes = 320 * 1024 * 1024, maxCalls = 16 } = {}) {
    this.socket = socket
    this.maxBytes = maxBytes
    this.maxCalls = maxCalls
    this.pending = new Map()
    this.running = new Map()
    this.waiters = new Set()
    this.closed = false
    const decoder = new StringDecoder('utf8')
    let parts = [], size = 0
    socket.on('data', data => {
      const text = decoder.write(data)
      let start = 0, end
      while ((end = text.indexOf('\n', start)) >= 0) {
        const part = text.slice(start, end)
        size += Buffer.byteLength(part)
        if (size > maxBytes) { this.close(); return }
        parts.push(part)
        const line = parts.join(''); parts = []; size = 0; start = end + 1
        try { this.receive(JSON.parse(line)) } catch { this.close(); return }
      }
      const tail = text.slice(start)
      size += Buffer.byteLength(tail)
      if (size > maxBytes) { this.close(); return }
      if (tail) parts.push(tail)
    })
    socket.on('error', () => this.close())
    socket.on('close', () => this.close())
  }
  static inherited() { return new ModelChannel(new Socket({ fd: Number(process.env.GOOCI_MODEL_FD), readable: true, writable: true })) }
  send(frame) {
    if (this.closed) throw new ModelChannelError('MODEL_CHANNEL_CLOSED')
    const line = JSON.stringify(frame) + '\n'
    if (Buffer.byteLength(line) > this.maxBytes) throw new ModelChannelError('MODEL_PAYLOAD_TOO_LARGE', '模型请求内容过大。')
    this.socket.write(line)
  }
  serve(handler) { this.handler = handler }
  receive(frame) {
    if (!frame || typeof frame.id !== 'string') throw new Error('Invalid model frame')
    if (frame.type === 'request') {
      if (!this.handler || this.running.has(frame.id)) throw new Error('Invalid model request')
      if (this.running.size >= this.maxCalls) { this.send({ type: 'error', id: frame.id, code: 'MODEL_BUSY' }); return }
      const task = { controller: new AbortController() }
      this.running.set(frame.id, task)
      const emit = async value => {
        task.controller.signal.throwIfAborted()
        await new Promise((resolve, reject) => {
          const signal = task.controller.signal
          const aborted = () => { cleanup(); reject(new ModelChannelError('ABORTED')) }
          const cleanup = () => { signal.removeEventListener('abort', aborted); task.ack = undefined }
          task.ack = () => { cleanup(); resolve() }
          signal.addEventListener('abort', aborted, { once: true })
          try { this.send({ type: 'value', id: frame.id, value }) } catch (error) { cleanup(); reject(error) }
        })
      }
      void Promise.resolve().then(() => { task.controller.signal.throwIfAborted(); return this.handler(frame.method, frame.payload, task.controller.signal, emit) }).then(() => {
        if (!this.closed) this.send({ type: 'end', id: frame.id })
      }, error => {
        if (!this.closed) this.send({ type: 'error', id: frame.id, code: error instanceof ModelChannelError ? error.code : 'MODEL_UNAVAILABLE' })
      }).finally(() => this.running.delete(frame.id))
      return
    }
    if (frame.type === 'cancel') { this.running.get(frame.id)?.controller.abort(); return }
    if (frame.type === 'ack') { this.running.get(frame.id)?.ack?.(); return }
    const pending = this.pending.get(frame.id)
    if (pending) { pending.frames.push(frame); pending.wake?.(); pending.wake = undefined }
  }
  async * values(method, payload, signal) {
    signal?.throwIfAborted()
    while (this.pending.size >= this.maxCalls) {
      if (this.closed) throw new ModelChannelError('MODEL_CHANNEL_CLOSED')
      await new Promise(resolve => {
        const wake = () => { this.waiters.delete(wake); signal?.removeEventListener('abort', wake); resolve() }
        this.waiters.add(wake); signal?.addEventListener('abort', wake, { once: true })
        if (signal?.aborted) wake()
      })
      signal?.throwIfAborted()
    }
    const id = randomUUID(), pending = { frames: [] }
    this.pending.set(id, pending)
    const abort = () => { pending.wake?.(); pending.wake = undefined }
    signal?.addEventListener('abort', abort, { once: true })
    try {
      this.send({ type: 'request', id, method, payload })
      while (true) {
        signal?.throwIfAborted()
        if (this.closed) throw new ModelChannelError('MODEL_CHANNEL_CLOSED')
        if (!pending.frames.length) { await new Promise(resolve => { pending.wake = resolve }); continue }
        const frame = pending.frames.shift()
        if (frame.type === 'end') return
        if (frame.type === 'error') throw new ModelChannelError(frame.code)
        if (frame.type !== 'value') throw new ModelChannelError('MODEL_PROTOCOL_ERROR')
        yield frame.value
        this.send({ type: 'ack', id })
      }
    } finally {
      signal?.removeEventListener('abort', abort)
      this.pending.delete(id)
      this.waiters.values().next().value?.()
      if (!this.closed) this.send({ type: 'cancel', id })
    }
  }
  async request(method, payload = {}, signal) {
    let result
    for await (const value of this.values(method, payload, signal)) result = value
    return result
  }
  close() {
    if (this.closed) return
    this.closed = true
    for (const pending of this.pending.values()) pending.wake?.()
    for (const wake of [...this.waiters]) wake()
    for (const task of this.running.values()) task.controller.abort()
    this.socket.destroy()
  }
}
