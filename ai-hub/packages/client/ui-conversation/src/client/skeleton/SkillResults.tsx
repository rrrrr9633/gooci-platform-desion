import { useEffect, useRef, useState } from 'react'
import { decodeBytes, exchange, validSkillName } from '../input/skill-exchange.ts'
import css from './SkillPanel.module.css'

type RecordScope = { id: string; taskId: string; versionId: string; expiresAt: string }
type Artifact = RecordScope & { name: string; size: number; createdAt: string }
type Proposal = RecordScope & {
  operation: string; targetId: string; state: string; before: unknown; after: unknown
}
type Content = { name: string; mime: string; base64: string }

async function items<T>(session: string, action: 'artifacts' | 'pending', signal: AbortSignal) {
  const result = await exchange<{ items: T[] }>(session, { action, payload: {} }, signal)
  if (!Array.isArray(result.items)) throw new Error('列表格式无效。')
  return result.items
}
function message(error: unknown) {
  return error instanceof Error ? error.message : '操作失败，请刷新后重试。'
}
function scope(item: RecordScope) {
  return <details><summary>任务与版本</summary>任务：{item.taskId}<br />版本：{item.versionId}</details>
}

export function SkillResults({ session, running }: { session: string; running: boolean }) {
  const [revision, setRevision] = useState(0)
  const [artifacts, setArtifacts] = useState<Artifact[]>([])
  const [pending, setPending] = useState<Proposal[]>([])
  const [loading, setLoading] = useState(true)
  const [errors, setErrors] = useState<string[]>([])
  const [status, setStatus] = useState('')
  const [busy, setBusy] = useState(false)
  const [preview, setPreview] = useState<{ id: string; text: string }>()
  const active = useRef<AbortController>()
  useEffect(() => () => active.current?.abort(), [])
  useEffect(() => {
    const request = new AbortController()
    const { signal } = request
    setLoading(true)
    setPreview(undefined)
    setErrors([])
    // Data access can be disabled even when the employee has artifact access.
    void Promise.allSettled([items<Artifact>(session, 'artifacts', signal), items<Proposal>(session, 'pending', signal)])
      .then(([files, proposals]) => {
        if (signal.aborted) return
        setArtifacts(files.status === 'fulfilled' ? files.value : [])
        setPending(proposals.status === 'fulfilled' ? proposals.value : [])
        const failures = []
        if (files.status === 'rejected') failures.push(`成果：${message(files.reason)}`)
        if (proposals.status === 'rejected') failures.push(`写入：${message(proposals.reason)}`)
        setErrors(failures)
        setLoading(false)
      })
    return () => request.abort()
  }, [session, revision, running])

  const refresh = () => setRevision(previous => previous + 1)
  async function run(job: (signal: AbortSignal) => Promise<void>, reload = false) {
    if (active.current) return
    const controller = new AbortController()
    active.current = controller
    setBusy(true)
    setStatus('处理中…')
    try {
      await job(controller.signal)
    } catch (error) {
      if (!controller.signal.aborted) setStatus(message(error))
    } finally {
      active.current = undefined
      if (!controller.signal.aborted) {
        setBusy(false)
        if (reload) refresh()
      }
    }
  }
  function fetchFile(item: Artifact, action: 'preview' | 'download') {
    setPreview(undefined)
    void run(async signal => {
      const file = await exchange<Content>(session, { action, payload: { id: item.id } }, signal)
      signal.throwIfAborted()
      if (file.name !== item.name || !validSkillName(file.name)) throw new Error('成果名称无效。')
      const bytes = decodeBytes(file.base64)
      if (action === 'preview') {
        setPreview({ id: item.id, text: new TextDecoder('utf-8', { fatal: true }).decode(bytes) })
        setStatus('')
        return
      }
      const link = document.createElement('a')
      link.download = file.name
      const url = URL.createObjectURL(new Blob([bytes], { type: file.mime }))
      link.href = url
      try { link.click() } finally { setTimeout(() => URL.revokeObjectURL(url), 1000) }
      setStatus(`已请求下载 ${file.name}`)
    })
  }
  function decide(proposal: Proposal, action: 'confirm' | 'cancel') {
    const { id, operation, targetId } = proposal
    void run(async signal => {
      const appWrite = operation === 'app.propose' && action === 'confirm'
      const uncertain = `提案 ${id} 的写入结果不明。请联系管理员核对业务记录，不要重复提交。`
      const result = await exchange<{ id: string; state: string }>(session, { action, payload: { id } }, signal)
        .catch(error => {
          if (appWrite && !signal.aborted) {
            setPending(rows => rows.filter(item => item.id !== id))
            throw new Error(uncertain)
          }
          throw error
        })
      signal.throwIfAborted()
      if (appWrite && (result.id !== id || result.state !== 'confirmed')) {
        setPending(rows => rows.filter(item => item.id !== id))
        setStatus(uncertain)
        return
      }
      if (result.id !== id || result.state !== (action === 'confirm' ? 'confirmed' : 'cancelled')) {
        throw new Error('未能核实写入状态，请刷新后核对。')
      }
      setPending(rows => rows.filter(item => item.id !== id))
      setStatus(`${operation} · ${appWrite ? id : targetId}：${result.state === 'confirmed' ? '已确认写入' : '已取消'}`)
    }, true)
  }
  return <section aria-label="本会话成果与业务写入">
    <header><strong>本会话</strong><button type="button" disabled={loading || busy} onClick={refresh}>刷新状态</button></header>
    <div role="status">{loading ? '正在刷新…' : status}</div>
    {errors.map(error => <p key={error} role="alert">{error}</p>)}
    <fieldset disabled={busy || loading}>
      <h3>待确认的业务写入</h3>
      {!loading && !pending.length && !errors.length && <p>没有待确认的写入。</p>}
      {pending.map(p => <article key={p.id}>
        <strong>{p.operation === 'app.propose' ? `应用写入 · 提案 ${p.id}` : `${p.operation} · 目标 ${p.targetId}`}</strong>
        <p>待确认 · {new Date(p.expiresAt).toLocaleString()} 到期</p>
        {scope(p)}
        {p.operation === 'app.propose' ? <div>
          <p>请核对应用、动作、版本、方法和实际参数（args）。确认后将向业务包提交一次。</p>
          <pre dir="ltr" style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{JSON.stringify(p.after, null, 2)}</pre>
        </div> : <div className={css.diff}>
          <div>写入前<pre>{JSON.stringify(p.before, null, 2)}</pre></div>
          <div>写入后<pre>{JSON.stringify(p.after, null, 2)}</pre></div>
        </div>}
        {p.state === 'pending' && <footer>
          <button type="button" onClick={() => decide(p, 'cancel')}>取消写入</button>
          <button type="button" onClick={() => decide(p, 'confirm')}>确认写入</button>
        </footer>}
      </article>)}
      <h3>智能体成果</h3>
      {!loading && !artifacts.length && !errors.length && <p>本会话暂无成果。</p>}
      {artifacts.map(item => <article key={item.id}>
        <strong>{item.name}</strong> · {item.size} 字节
        <p>{new Date(item.createdAt).toLocaleString()} 生成 · {new Date(item.expiresAt).toLocaleString()} 到期</p>
        {scope(item)}
        <footer>
          <button type="button" aria-expanded={preview?.id === item.id}
            onClick={() => preview?.id === item.id ? setPreview(undefined) : fetchFile(item, 'preview')}>
            {preview?.id === item.id ? '收起预览' : '预览'}
          </button>
          <button type="button" onClick={() => fetchFile(item, 'download')}>下载</button>
        </footer>
        {preview?.id === item.id && <pre tabIndex={0}>{preview.text}</pre>}
      </article>)}
    </fieldset>
  </section>
}
