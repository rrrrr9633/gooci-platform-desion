import { useEffect, useState } from 'react'
import css from './PlantReviewPage.module.css'

const LABELS = {
  draft: '草稿', submitted: '待审核', approved: '审核通过', rejected: '已退回', planted: '已上线', offline: '已下线',
}
const MODES = { temporary: '临时运行', resident: '常驻服务' }
const SERVICE_STATES = { running: '运行中', starting: '启动中', failed: '启动失败', stopped: '已停止' }
type Plant = {
  id: string
  appCode: string
  appName: string
  sandboxRel: string
  status: keyof typeof LABELS
  mode?: keyof typeof MODES
  serviceState?: keyof typeof SERVICE_STATES
  serviceMessage?: string
  reviewNote?: string
  entryPath?: string
  updatedAt: string
}

async function request<T>(path: string, body?: object): Promise<T> {
  const response = await fetch(`/gooci/plants${path}`, {
    credentials: 'same-origin',
    ...(body === undefined ? {} : {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    }),
  })
  const result: unknown = await response.json().catch(() => undefined)
  if (!response.ok || !result || typeof result !== 'object') {
    const message = result && typeof result === 'object' && 'message' in result ? result.message : undefined
    throw new Error(typeof message === 'string' ? message : `请求失败（${response.status}）`)
  }
  return result as T
}

async function loadPlants() {
  const { plants } = await request<{ plants: Plant[] }>('')
  if (!Array.isArray(plants)) throw new Error('项目列表加载失败，请刷新重试')
  return plants
}

/**
 * A confirmation applies only to the displayed project revision. The server authorizes every change.
 * Mode changes preserve the open project and never submit a review or publish the project.
 */
export function PlantReviewPage() {
  const [plants, setPlants] = useState<Plant[]>([])
  const [shortName, setShortName] = useState('')
  const [note, setNote] = useState('')
  const [manualTarget, setTarget] = useState<string>()
  const [suggestion, setSuggestion] = useState<{ row: Plant; url: string }>()
  const [selected, setSelected] = useState('')
  const current = plants.find(row => row.id === selected && row.status === 'approved')
  const target = manualTarget ?? (suggestion && suggestion.row === current ? suggestion.url : '')

  useEffect(() => {
    if (!current || manualTarget !== undefined) return
    let active = true
    void request<{ id: string; status: string; suggestedUrl?: string }>(`/${current.id}`).then(detail => {
      if (active && detail.id === current.id && detail.status === 'approved' && detail.suggestedUrl) {
        setSuggestion({ row: current, url: detail.suggestedUrl })
      }
    }).catch(() => { /* Manual entry remains available without Docker. */ })
    return () => { active = false }
  }, [current, manualTarget])
  const [confirm, setConfirm] = useState<'offline' | 'revoke' | 'delete' | ''>('')
  const [activity, setActivity] = useState<'loading' | 'action' | 'mode' | null>('loading')
  const busy = activity !== null
  const [error, setError] = useState('')

  function select(id: string, confirmAction: 'offline' | 'revoke' | 'delete' | '' = '') {
    setSelected(id)
    setConfirm(confirmAction)
    setNote('')
    setTarget(undefined)
    setSuggestion(undefined)
    setError('')
  }

  useEffect(() => {
    let revision = 0
    const refresh = () => {
      const active = ++revision
      void loadPlants().then(items => {
        if (active !== revision) return
        setPlants(items)
        setError('')
      }).catch((cause: unknown) => {
        if (active === revision) setError(cause instanceof Error ? cause.message : '加载失败')
      }).finally(() => {
        if (active === revision) setActivity(previous => previous === 'loading' ? null : previous)
      })
    }
    window.addEventListener('gooci:plants-changed', refresh)
    refresh()
    return () => {
      revision++
      window.removeEventListener('gooci:plants-changed', refresh)
    }
  }, [])

  async function run(operation: () => Promise<void>, kind: 'action' | 'mode' | 'loading' = 'action') {
    if (busy) return
    setActivity(kind)
    setError('')
    try { await operation() }
    catch (cause) {
      const message = cause instanceof Error ? cause.message : '操作失败'
      setError(kind === 'mode' ? `切换运行模式失败：${message}` : message)
    }
    finally { setActivity(null) }
  }

  function action(row: Plant, name: string, body: object = {}) {
    void run(async () => {
      const next = await request<Plant>(`/${row.id}/${name}`, body)
      if (next.id !== row.id || !Object.hasOwn(LABELS, next.status)) throw new Error('状态未确认，请刷新列表')
      if (name === 'mode' && (!('mode' in body) || (next.mode ?? 'temporary') !== body.mode)) {
        throw new Error('运行模式未确认，请刷新列表')
      }
      setPlants(items => items.map(item => item.id === next.id ? next : item))
      if (name !== 'mode') select('')
    }, name === 'mode' ? 'mode' : 'action')
  }

  function remove(row: Plant) {
    void run(async () => {
      const next = await request<{ id: string }>(`/${row.id}/delete`, { updatedAt: row.updatedAt })
      if (next.id !== row.id) throw new Error('删除结果未确认，请刷新列表')
      setPlants(items => items.filter(item => item.id !== row.id))
      select('')
    })
  }

  return (
    <section className={css.page} aria-labelledby="business-page-title" aria-busy={busy}>
      <h1 id="business-page-title">自研系统管理</h1>
      <form className={css.line} onSubmit={event => {
        event.preventDefault()
        void run(async () => {
          const created = await request<Plant>('', { shortName })
          setPlants(items => [created, ...items])
          select(created.id)
          setShortName('')
        })
      }}>
        <label htmlFor="plant-short-name">项目缩写</label>
        <input id="plant-short-name" required pattern="[A-Z][A-Z0-9_]{0,31}" maxLength={32} value={shortName}
          autoComplete="off" aria-describedby="plant-short-name-tip" disabled={busy}
          onChange={event => { setShortName(event.target.value.toUpperCase()) }} placeholder="例如 MES" />
        <button type="submit" className={css.primary} disabled={busy}>创建项目</button>
      </form>
      <p id="plant-short-name-tip">请输入大写英文缩写，例如 MES 或 QMS。模块代码自动生成。</p>
      <div className={css.toolbar}>
        <h2>审核上线</h2>
        <button type="button" disabled={busy} onClick={() => {
          void run(async () => {
            setPlants(await loadPlants())
            select('')
          }, 'loading')
        }}>刷新</button>
      </div>
      {error && <p role="alert">{error}</p>}
      {!busy && !error && plants.length === 0 && <p>还没有项目，输入缩写即可创建。</p>}
      <ul>{plants.map(row => {
        const open = row.id === selected
        const live = row.status === 'planted'
        const approved = row.status === 'approved'
        const label = live ? '下线' : '撤销审核'
        const pending = open && confirm
        return (
          <li key={row.id}>
            <div className={css.row}>
              <button type="button" className={css.project} aria-expanded={open} disabled={busy}
                aria-label={`${row.appName} · ${row.appCode} · ${LABELS[row.status]}`}
                onClick={() => { select(open ? '' : row.id) }}>
                <span>{row.appName}<code>{row.appCode}</code></span>
                <span data-state={row.status}>{LABELS[row.status]}</span>
              </button>
              {(live || approved) && <button type="button" className={css.danger} disabled={busy}
                onClick={() => { select(row.id, live ? 'offline' : 'revoke') }}>{label}</button>}
              <button type="button" className={css.danger} disabled={busy}
                onClick={() => { select(row.id, 'delete') }}>删除</button>
              <button type="button" disabled={busy} aria-expanded={open}
                onClick={() => { select(open ? '' : row.id) }}>{open ? '收起' : '详情'}</button>
            </div>
            {pending && <div className={css.line} role="group" aria-label={`确认${pending === 'delete' ? '删除' : label}`}>
              <p>“{row.appName}”{pending === 'delete'
                ? '将被永久删除，项目文件与数据不可恢复。'
                : pending === 'offline' ? '将从工作台移除。服务不会停止，项目文件和数据保留。' : '将退回草稿，需重新提交审核。'}</p>
              <button type="button" disabled={busy} onClick={() => { select('') }}>取消</button>
              {pending === 'delete' ? <button type="button" className={css.danger} disabled={busy} onClick={() => { remove(row) }}>确认删除</button>
                : <button type="button" className={css.danger} disabled={busy} onClick={() => {
                  action(row, pending, { updatedAt: row.updatedAt })
                }}>确认{label}</button>}
            </div>}
            {open && !confirm && <article>
              <p>项目目录：<code>{row.sandboxRel}</code></p>
              <p>已接入 AI 开发会话：在对话中说明要开发的自研系统，AI 会读取上方系统清单与该项目沙箱，只在对应目录内编写代码。</p>
              <div className={css.line} role="group" aria-label={`${row.appName} 的运行模式`}>
                <span>运行模式</span>
                {(['temporary', 'resident'] as const).map(mode => {
                  const active = mode === (row.mode ?? 'temporary')
                  return <button key={mode} type="button" aria-pressed={active} disabled={busy}
                    className={active ? css.primary : undefined}
                    onClick={() => { if (!active) action(row, 'mode', { mode }) }}>{MODES[mode]}</button>
                })}
                {activity === 'mode' && <span role="status">正在切换运行模式…</span>}
              </div>
              <p>临时运行不会自动启动。常驻服务由中台托管，中台重启后自动恢复。切换模式不会发布项目。</p>
              {(row.serviceState || row.serviceMessage) && <p role={row.serviceState === 'failed' ? 'alert' : 'status'}>
                服务状态：{row.serviceState && SERVICE_STATES[row.serviceState]}
                {row.serviceState && row.serviceMessage && ' · '}{row.serviceMessage}
              </p>}
              {row.reviewNote && <p>审核意见：{row.reviewNote}</p>}
              {live && <p>工作台入口：<code>{row.entryPath}</code></p>}
              {(row.status === 'draft' || row.status === 'rejected' || row.status === 'offline') &&
                <button type="button" className={css.primary} disabled={busy} onClick={() => { action(row, 'submit') }}>提交审核</button>}
              {row.status === 'submitted' && <div className={css.line}>
                <input aria-label="审核意见" placeholder="审核意见（可选）" maxLength={500} disabled={busy}
                  value={note} onChange={event => { setNote(event.target.value) }} />
                <button type="button" className={css.primary} disabled={busy}
                  onClick={() => { action(row, 'review', { decision: 'approve', note }) }}>审核通过</button>
                <button type="button" disabled={busy} onClick={() => { action(row, 'review', { decision: 'reject', note }) }}>退回</button>
                <button type="button" disabled={busy} onClick={() => { action(row, 'withdraw') }}>撤回审核</button>
              </div>}
              {approved && <form className={css.line} onSubmit={event => {
                event.preventDefault()
                action(row, 'publish', { targetUrl: target.trim() })
              }}>
                <input type="url" required maxLength={300} aria-label="上线目标地址" placeholder="上线目标地址" disabled={busy}
                  value={target} onChange={event => { setTarget(event.target.value) }} />
                <button type="submit" className={css.primary} disabled={busy || !target.trim()}>上线到工作台</button>
              </form>}
            </article>}
          </li>
        )
      })}</ul>
      {activity === 'loading' && <p role="status">正在加载项目…</p>}
      {activity === 'action' && <p role="status">正在处理…</p>}
    </section>
  )
}
