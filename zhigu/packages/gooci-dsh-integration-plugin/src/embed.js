/* Cookie-free native DSH carrier. Credentials stay in this document's closure. */
(async () => {
  const config = window.__GOOCI_EMBED_CONFIG__
  delete window.__GOOCI_EMBED_CONFIG__
  let pkceChallenge
  const nativeFetch = window.fetch.bind(window), NativeWebSocket = window.WebSocket
  let token, handshake, renewTimer, handshakeTimer, ui, started = false, stopped = false
  const blobs = new Set(), sockets = new Set()
  const encode = bytes => btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '')
  const random = () => encode(crypto.getRandomValues(new Uint8Array(32)))
  const notify = data => window.parent.postMessage(data, config.parentOrigin)
  const fail = message => {
    stopped = true; clearTimeout(renewTimer); clearTimeout(handshakeTimer)
    ui?.close()
    for (const socket of sockets) socket.close()
    const error = document.createElement('div'); error.setAttribute('role', 'alert'); error.textContent = message
    error.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:Canvas;color:CanvasText;display:grid;place-content:center;padding:32px;font:16px system-ui'
    const root = document.body ?? document.documentElement
    root.append(error); notify({ type: 'dsh:error', clientId: config.clientId, message })
  }
  const json = async response => { const result = await response.json(); if (!response.ok) throw Error(result.message ?? 'AI 助手连接失败'); return result }
  const request = async (input, init = {}) => {
    const target = new URL(input instanceof Request ? input.url : input, document.baseURI)
    if (target.origin !== location.origin) return nativeFetch(input, init)
    const headers = new Headers(init.headers ?? (input instanceof Request ? input.headers : undefined))
    headers.set('Authorization', 'Bearer ' + token)
    return nativeFetch(input instanceof Request ? new Request(input, { ...init, headers, credentials: 'omit' }) : target, { ...init, headers, credentials: 'omit' })
  }
  const blobUrl = blob => { const url = URL.createObjectURL(blob); blobs.add(url); return url }
  const loadBundle = async url => {
    const response = await request(new URL(url, document.baseURI))
    if (!response.ok) throw Error('AI 助手组件加载失败')
    const src = blobUrl(new Blob([await response.text()], { type: 'text/javascript' }))
    await new Promise((resolve, reject) => {
      const script = document.createElement('script'); script.src = src
      script.onload = () => { script.remove(); resolve() }; script.onerror = () => reject(Error('AI 助手组件加载失败'))
      document.head.append(script)
    })
  }
  class EmbeddedWebSocket extends EventTarget {
    static CONNECTING = 0; static OPEN = 1; static CLOSING = 2; static CLOSED = 3
    CONNECTING = 0; OPEN = 1; CLOSING = 2; CLOSED = 3
    socket; state = 0; binary = 'blob'; closed = false
    constructor(url, protocols) {
      super(); this.url = String(url); sockets.add(this)
      const target = new URL(url, document.baseURI)
      if (target.host !== location.host || !['ws:', 'wss:'].includes(target.protocol)) throw Error('嵌入连接来源无效')
      request('/embed-api/v1/ws-ticket', { method: 'POST' }).then(json).then(({ ticket }) => {
        if (this.closed) return
        target.searchParams.set('gooci_ws', ticket)
        this.socket = protocols ? new NativeWebSocket(target, protocols) : new NativeWebSocket(target)
        this.socket.binaryType = this.binary
        for (const type of ['open', 'message', 'error', 'close']) this.socket.addEventListener(type, event => {
          if (type === 'close') sockets.delete(this)
          const forwarded = type === 'message' ? new MessageEvent(type, { data: event.data }) : type === 'close' ? new CloseEvent(type, { code: event.code, reason: event.reason, wasClean: event.wasClean }) : new Event(type)
          this.dispatchEvent(forwarded); this['on' + type]?.(forwarded)
        })
      }).catch(() => {
        this.state = 3; sockets.delete(this)
        for (const event of [new Event('error'), new CloseEvent('close', { code: 1006 })]) { this.dispatchEvent(event); this['on' + event.type]?.(event) }
      })
    }
    get readyState() { return this.socket?.readyState ?? this.state }
    get bufferedAmount() { return this.socket?.bufferedAmount ?? 0 }
    get protocol() { return this.socket?.protocol ?? '' }
    get extensions() { return this.socket?.extensions ?? '' }
    get binaryType() { return this.binary }
    set binaryType(value) { this.binary = value; if (this.socket) this.socket.binaryType = value }
    send(data) { if (!this.socket || this.socket.readyState !== 1) throw new DOMException('WebSocket is not open', 'InvalidStateError'); this.socket.send(data) }
    close(code, reason) { this.closed = true; this.state = 3; sockets.delete(this); this.socket?.close(code, reason) }
  }
  const begin = async () => {
    if (stopped) return
    const verifier = random(), nonce = random()
    handshake = { verifier, nonce, exchanging: false }
    const challenge = await pkceChallenge(verifier)
    notify({ type: 'dsh:ready', clientId: config.clientId, embed_nonce: nonce, code_challenge: challenge, code_challenge_method: 'S256' })
    clearTimeout(handshakeTimer); handshakeTimer = setTimeout(() => fail('登录握手超时，请在业务系统中重试。'), 45000)
  }
  const media = () => {
    const loaded = new WeakMap()
    const scan = () => {
      for (const element of document.querySelectorAll('img[src],video[src],audio[src],source[src]')) {
        const src = element.getAttribute('src'); if (!src || loaded.get(element) === src) continue
        const url = new URL(src, document.baseURI)
        if (url.origin !== location.origin || !url.pathname.startsWith('/api/')) continue
        loaded.set(element, src)
        request(url).then(async response => { if (response.ok && element.getAttribute('src') === src) element.src = blobUrl(await response.blob()) }).catch(() => {})
      }
    }
    const observer = new MutationObserver(scan); observer.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] })
    document.addEventListener('click', async event => {
      const link = event.target.closest?.('a[href]'); if (!link) return
      const url = new URL(link.href, document.baseURI)
      if (url.origin !== location.origin || !url.pathname.startsWith('/api/')) return
      event.preventDefault()
      const response = await request(url); if (!response.ok) return
      const download = document.createElement('a'); download.href = blobUrl(await response.blob()); download.download = link.download || url.searchParams.get('path')?.split('/').pop() || 'download'; download.click()
    })
  }
  const boot = async () => {
    const { createEmbedUiBridge } = await import('/assets/gooci-embed-ui.js')
    ui = createEmbedUiBridge({ clientId: config.clientId, channelId: random(), send: notify })
    window.fetch = request; window.WebSocket = EmbeddedWebSocket
    window.__GOOCI_EMBED__ = { ui, logout: async () => { await request('/embed-api/v1/session/logout', { method: 'POST' }); fail('已退出 AI 助手，请从业务系统重新进入。') } }
    window.__DSH_TRANSPORT__ = { fetch: request, loadBundle }
    const response = await request('/')
    if (!response.ok) throw Error('AI 助手运行环境初始化失败')
    const doc = new DOMParser().parseFromString(await response.text(), 'text/html')
    doc.querySelectorAll('link[rel="preload"],link[rel="modulepreload"]').forEach(el => el.remove())
    doc.querySelectorAll('base').forEach(el => el.remove())
    const base = doc.createElement('base'); base.href = location.origin + '/'; doc.head.prepend(base)
    for (const link of doc.querySelectorAll('link[href]')) {
      const url = new URL(link.getAttribute('href'), location.origin + '/')
      if (url.origin !== location.origin) throw Error('AI 助手样式来源无效')
      if (link.rel === 'stylesheet') {
        const resource = await request(url); if (!resource.ok) throw Error('AI 助手样式加载失败')
        const css = (await resource.text()).replace(/url\((['"]?)([^)'"]+)\1\)/g, (all, quote, value) => value.startsWith('data:') ? all : 'url(' + JSON.stringify(new URL(value, url).href) + ')')
        link.href = blobUrl(new Blob([css], { type: 'text/css' }))
      } else link.href = url.href
    }
    for (const script of doc.querySelectorAll('script[src]')) {
      const url = new URL(script.getAttribute('src'), location.origin + '/')
      if (url.origin !== location.origin) throw Error('AI 助手启动资源来源无效')
      if (url.pathname.startsWith('/plugins/')) {
        const resource = await request(url); if (!resource.ok) throw Error('AI 助手组件初始化失败')
        script.src = blobUrl(new Blob([await resource.text()], { type: 'text/javascript' }))
      } else script.src = url.href
    }
    document.open(); document.write('<!doctype html>' + doc.documentElement.outerHTML); document.close()
    window.addEventListener('message', receive)
    if (!document.body) await new Promise(resolve => document.addEventListener('DOMContentLoaded', resolve, { once: true }))
    media(); started = true
  }
  async function receive(event) {
    if (event.origin !== config.parentOrigin || event.source !== window.parent || !event.data || stopped) return
    if (event.data.type === 'dsh:ui:request') { ui?.receive(event.data); return }
    if (event.data.type === 'dsh:logout') { await window.__GOOCI_EMBED__?.logout(); return }
    if (event.data.type !== 'dsh:ticket' || event.data.embed_nonce !== handshake?.nonce || handshake.exchanging || typeof event.data.ticket !== 'string') return
    handshake.exchanging = true
    try {
      const result = await json(await nativeFetch('/embed-api/v1/session/exchange', { method: 'POST', credentials: 'omit', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ ticket: event.data.ticket, code_verifier: handshake.verifier, embed_nonce: handshake.nonce }) }))
      token = result.access_token; clearTimeout(handshakeTimer)
      if (!started) await boot()
      notify({ type: 'dsh:authenticated', clientId: config.clientId, embed_nonce: handshake.nonce })
      clearTimeout(renewTimer); renewTimer = setTimeout(begin, Math.max(10000, (result.expires_in - 60) * 1000))
    } catch (error) { fail(error.message) }
  }
  window.addEventListener('message', receive)
  try {
    const cryptoSupport = await import('/assets/gooci-embed-crypto.js')
    pkceChallenge = cryptoSupport.pkceChallenge
    cryptoSupport.installRandomUuid()
    await begin()
  } catch (error) { fail(error.message) }
})()
