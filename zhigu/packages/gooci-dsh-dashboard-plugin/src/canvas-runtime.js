/* This file runs only inside sandbox="allow-scripts" (opaque origin). */
(() => {
  'use strict'
  const nonce = document.currentScript.nonce
  let port, current, spec, initialized = false
  const subscribers = new Set(), root = document.getElementById('canvas')
  function report(error) {
    const message = String(error?.message ?? error).slice(0, 600)
    document.getElementById('canvas-error').textContent = '页面运行错误：' + message
    port?.postMessage({ type: 'error', message })
  }
  addEventListener('error', event => report(event.error ?? event.message))
  addEventListener('unhandledrejection', event => report(event.reason))
  function scale() {
    if (!spec) return
    const { width, height } = spec.presentation, factor = Math.min(innerWidth / width, innerHeight / height)
    root.style.width = width + 'px'; root.style.height = height + 'px'
    root.style.transform = `translate(-50%, -50%) scale(${factor})`
  }
  new ResizeObserver(scale).observe(document.documentElement)
  const notify = callback => { try { Promise.resolve(callback(current)).catch(report) } catch (e) { report(e) } }
  window.dashboard = Object.freeze({
    onData(callback) { if (typeof callback !== 'function') throw Error('onData requires a function'); subscribers.add(callback); if (current) notify(callback); return () => subscribers.delete(callback) },
    rows(result) { return (result?.rows ?? []).map(row => Object.fromEntries(result.columns.map((c, i) => [c.name, row[i]]))) },
    setFilter(id, value) { port?.postMessage({ type: 'filter', id, value }) },
    setPage(id, offset) { port?.postMessage({ type: 'page', id, offset }) },
    refresh() { port?.postMessage({ type: 'refresh' }) },
  })
  addEventListener('message', event => {
    if (initialized || event.source !== parent || event.data?.type !== 'gooci:canvas:init' || !event.ports[0]) return
    initialized = true; port = event.ports[0]; spec = event.data.spec
    port.onmessage = ({ data }) => {
      if (data?.type !== 'data') return
      current = { data: data.data, errors: data.errors, loading: data.loading ?? [], filters: data.filters, spec }
      for (const fn of subscribers) notify(fn)
    }
    try {
      scale()
      const style = document.createElement('style'); style.textContent = spec.presentation.css ?? ''; document.head.append(style)
      if (spec.presentation.mode === 'industrial') window.renderIndustrial(root, spec)
      else {
        const doc = new DOMParser().parseFromString(spec.presentation.html, 'text/html')
        // No subframes, navigation markup, forms or executable HTML handlers.
        doc.querySelectorAll('script,iframe,frame,object,embed,base,meta,link,form').forEach(e => e.remove())
        doc.querySelectorAll('*').forEach(e => { for (const a of [...e.attributes]) if (/^on/i.test(a.name) || ['href', 'xlink:href', 'action', 'formaction', 'target'].includes(a.name) && !a.value.startsWith('#')) e.removeAttribute(a.name) })
        root.replaceChildren(...[...doc.body.childNodes].map(e => document.importNode(e, true)))
        if (spec.presentation.js) { const script = document.createElement('script'); script.nonce = nonce; script.textContent = spec.presentation.js; document.body.append(script) }
      }
      port.postMessage({ type: 'ready' })
    } catch (e) { report(e) }
  })
})()
