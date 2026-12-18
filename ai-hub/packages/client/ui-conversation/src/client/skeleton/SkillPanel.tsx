import { useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { selectSkills, selectedSkills, watchSkills, type SkillChoice } from '../input/skill-selection.ts'
import { skillPost } from '../input/skill-exchange.ts'
import type { SkillWorkspace } from '../input/skill-workspace.ts'
import { SkillAttachments } from './SkillAttachments.tsx'
import { SkillResults } from './SkillResults.tsx'
import css from './SkillPanel.module.css'

type Draft = { name: string; text: string; archive: string; skill?: string; draftId?: string }
type Mine = {
  drafts: { draft_id: string; name: string; saved_at: string }[]
  versions: (SkillChoice & { approved: boolean | null; reason?: string; submitted_at: string; bundled: boolean })[]
}
type Stored = { draft_id: string; skill_id?: string; instructions: string; name: string; archive: string }
const tabs = ['租户智能体', '成果与写入', '我的提交', '上传智能体', '创建智能体'] as const
type Tab = typeof tabs[number]
const blank: Draft = { name: '', text: '', archive: '' }
function api<T>(action: string, params: object = {}) {
  return skillPost<T>('/gooci/skills', { action, ...params })
}
async function readFile(file: File) {
  if (/\.zip$/i.test(file.name)) {
    if (file.size > 716800) throw new Error('ZIP 上限为 700 KiB')
    const bytes = new Uint8Array(await file.arrayBuffer())
    let data = ''
    for (let i = 0; i < bytes.length; i += 8192) data += String.fromCharCode(...bytes.subarray(i, i + 8192))
    return { text: '', archive: btoa(data) }
  }
  if (!/\.md$/i.test(file.name) || file.size > 131072) throw new Error('请选择不超过 128 KiB 的 SKILL.md')
  return { text: new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer()), archive: '' }
}

export function SkillPanel({ session, locked, workspace, running }: {
  session: string; locked: boolean; workspace: SkillWorkspace | undefined; running: boolean
}) {
  const chosen = useSyncExternalStore(watchSkills, () => selectedSkills(session), () => selectedSkills(session))
  const dialog = useRef<HTMLDialogElement>(null)
  const [tab, setTab] = useState<Tab | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [choices, setChoices] = useState<SkillChoice[]>([])
  const [mine, setMine] = useState<Mine>({ drafts: [], versions: [] })
  const [draft, setDraft] = useState<Draft>(blank)
  const [requirement, setRequirement] = useState('')
  const [filename, setFilename] = useState('')
  useEffect(() => () => { if (selectedSkills(session).length) selectSkills(session, []) }, [session])
  function run(job: () => Promise<void>) {
    if (busy) return
    setBusy(true); setMessage('')
    void job().catch((e: unknown) => setMessage(e instanceof Error ? e.message : '操作失败')).finally(() => setBusy(false))
  }
  function show(next: Tab) {
    dialog.current?.showModal()
    setTab(next)
    run(async () => {
      if (next === '租户智能体') {
        setChoices([])
        const items = await api<SkillChoice[]>('catalog')
        setChoices(items)
        if (chosen.some(c => !items.some(item => item.revision_id === c.revision_id))) {
          setMessage('已选能力中有版本更新或权限变化，请移除失效项后重新选择。')
        }
      } else if (next === '我的提交') setMine(await api<Mine>('mine'))
    })
  }
  const remove = (id: string) => selectSkills(session, chosen.filter(c => c.revision_id !== id))
  const edit = (item: Draft) => {
    setDraft(item); setRequirement(''); setFilename(item.archive ? '已保存的 ZIP' : '')
    setTab(item.archive ? '上传智能体' : '创建智能体')
  }
  const submit = () => run(async () => {
    await api('submit', { draft })
    edit(blank); setTab('我的提交'); setMine(await api<Mine>('mine'))
    setMessage('已提交 OPS 审核。审核通过并获授权后才可选择。')
  })
  const chips = chosen.map(c => <button type="button" key={c.revision_id} disabled={locked}
    aria-label={`移除 ${c.name}`} onClick={() => remove(c.revision_id)}>{c.name} · v{c.version}{c.attachments?.length ? ` · ${c.attachments.length} 个附件` : ''} ×</button>)
  return <div className={css.skills} onKeyDown={e => e.stopPropagation()}>
    <button type="button" disabled={busy} onClick={() => show('我的提交')}>智能体</button>
    <button type="button" disabled={busy || locked} onClick={() => show('租户智能体')}>选择智能体能力</button>
    <button type="button" disabled={busy} onClick={() => show('成果与写入')}>成果与写入</button>
    {chips}
    <dialog ref={dialog} className={css.dialog} aria-label="智能体管理" onClose={() => setTab(null)}>
      <header><strong>智能体</strong><button type="button" onClick={() => dialog.current?.close()}>关闭</button></header>
      <nav>{tabs.map(t => <button type="button" key={t} disabled={busy} aria-pressed={tab === t} onClick={() => show(t)}>{t}</button>)}</nav>
      <div role="status">{busy ? '处理中…' : message}</div>
      {tab === '成果与写入' && <SkillResults session={session} running={running} />}
      <fieldset disabled={busy}>
        {tab === '租户智能体' && <>
          <p>可多选，最多 8 个，仅对下一次发送的任务生效。选中后可为该版本授权附件。</p>
          <div className={css.chips}>{chips}</div>
          {!busy && !choices.length && <p>暂无已授权的租户智能体。</p>}
          {choices.map(c => {
            const on = chosen.some(item => item.revision_id === c.revision_id)
            return <label key={c.revision_id}><input type="checkbox" checked={on} disabled={locked || (!on && chosen.length >= 8)}
              onChange={() => on ? remove(c.revision_id) : selectSkills(session, [...chosen.filter(x => x.skill_id !== c.skill_id), c])} /> {c.name} · v{c.version}</label>
          })}
          {!!chosen.length && <SkillAttachments session={session} chosen={chosen} locked={locked} workspace={workspace} run={run} />}
          <footer><button type="button" onClick={() => dialog.current?.close()}>完成选择（{chosen.length}）</button></footer>
        </>}
        {tab === '我的提交' && <>
          <h3>草稿</h3>
          {!mine.drafts.length && <p>没有未提交的草稿。</p>}
          {mine.drafts.map(d => <article key={d.draft_id}>
            <strong>{d.name || '未命名'}</strong> · {new Date(d.saved_at).toLocaleString()}
            <footer><button type="button" onClick={() => run(async () => {
              const item = await api<Stored>('draft', { id: d.draft_id })
              edit({ name: item.name, text: item.instructions, archive: item.archive, draftId: item.draft_id,
                ...(item.skill_id ? { skill: item.skill_id } : {}) })
            })}>继续编辑</button>
            <button type="button" onClick={() => {
              if (window.confirm('仅删除此草稿？')) run(async () => {
                await api('delete', { id: d.draft_id })
                if (draft.draftId === d.draft_id) setDraft(blank)
                setMine(await api<Mine>('mine'))
              })
            }}>删除草稿</button></footer>
          </article>)}
          <h3>审核记录</h3>
          {!mine.versions.length && <p>还没有提交过智能体。</p>}
          {mine.versions.map(v => <article key={v.revision_id}>
            <strong>{v.name} · v{v.version}</strong> · {v.approved == null ? '待审核' : v.approved ? '已通过' : '已驳回'}
            <p>{new Date(v.submitted_at).toLocaleString()}{v.reason && ` · ${v.reason}`}</p>
            <button type="button" onClick={() => run(async () => {
              const item = await api<{ instructions: string; archive?: string }>('open', { id: v.revision_id })
              edit({ skill: v.skill_id, name: v.name, text: item.archive ? '' : item.instructions, archive: item.archive || '' })
              setMessage(v.bundled ? '此版本包含 ZIP。修改时请替换完整压缩包。' : '修改后请重新提交审核。')
            })}>基于此版本编辑</button>
          </article>)}
        </>}
        {(tab === '上传智能体' || tab === '创建智能体') && <>
          <header><strong>{draft.skill ? '提交新版本' : '新建智能体'}</strong>
            <button type="button" onClick={() => { if (window.confirm('清空当前编辑内容，新建一份？')) edit(blank) }}>新建</button></header>
          <label>名称<input type="text" placeholder="例如：采购合同检查" maxLength={100} disabled={!!draft.skill}
            value={draft.name} onChange={e => setDraft({ ...draft, name: e.target.value })} /></label>
          {tab === '上传智能体' && <label>SKILL.md（128 KiB）或 ZIP（700 KiB）
            <input type="file" accept=".md,.zip" onChange={e => {
              const file = e.target.files?.[0]; e.target.value = ''
              if (file) run(async () => { const data = await readFile(file); setDraft({ ...draft, ...data }); setFilename(file.name) })
            }} /></label>}
          {draft.archive ? <p>{filename || '已载入 ZIP'} · 将提交整个压缩包。脚本仅供审核，不在宿主机执行。请在上传页替换文件。</p> : <>
            {tab === '创建智能体' && <>
              <label>AI 辅助编写<textarea rows={3} maxLength={4000} placeholder="说明用途、输入、规则和期望输出" value={requirement} onChange={e => setRequirement(e.target.value)} /></label>
              <button type="button" disabled={!requirement.trim()} onClick={() => {
                if (!draft.text || window.confirm('用 AI 生成的草稿替换当前正文？')) run(async () => {
                  const result = await api<{ text: string }>('assist', { requirement })
                  setDraft({ ...draft, text: result.text }); setMessage('草稿已生成，请检查后手动提交。')
                })
              }}>生成可编辑草稿</button>
            </>}
            <label>SKILL.md 正文<textarea rows={10} placeholder="用途、使用说明、权限需求、执行步骤、输出格式…" value={draft.text} onChange={e => setDraft({ ...draft, text: e.target.value })} /></label>
          </>}
          <footer><button type="button" onClick={() => run(async () => {
            const draftId = await api<string>('save', { draft }); setDraft({ ...draft, draftId }); setMessage('草稿已保存，尚未提交。')
          })}>保存草稿</button>
          <button type="button" disabled={!draft.name.trim() || (!draft.archive && !draft.text.trim())} onClick={submit}>提交审核</button></footer>
        </>}
      </fieldset>
    </dialog>
  </div>
}
