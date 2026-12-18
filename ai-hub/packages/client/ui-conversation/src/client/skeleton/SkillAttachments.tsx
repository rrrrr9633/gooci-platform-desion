import { useEffect, useRef, useState } from 'react'
import { maxSkillBytes, maxSkillFiles, validSkillName } from '../input/skill-exchange.ts'
import { selectSkills, selectedSkills, type SkillAttachment, type SkillChoice } from '../input/skill-selection.ts'
import type { SkillDirectory, SkillWorkspace } from '../input/skill-workspace.ts'
import css from './SkillPanel.module.css'

type Props = {
  session: string
  chosen: readonly SkillChoice[]
  locked: boolean
  workspace: SkillWorkspace | undefined
  run: (job: () => Promise<void>) => void
}

export function SkillAttachments({ session, chosen, locked, workspace, run }: Props) {
  const [picker, setPicker] = useState<{ version: string; folder: SkillDirectory }>()
  const controller = useRef<AbortController>()
  useEffect(() => () => controller.current?.abort(), [])
  const count = chosen.reduce((sum, choice) => sum + (choice.attachments?.length ?? 0), 0)
  function change(choice: SkillChoice, attachments: readonly SkillAttachment[]) {
    // An outstanding workspace read must not reinstate an old version or session.
    if (chosen !== selectedSkills(session)) return
    selectSkills(session, chosen.map(item => item === choice ? { ...item, attachments } : item))
  }
  function add(choice: SkillChoice, files: readonly File[], source: SkillAttachment['source']) {
    if (files.length + count > maxSkillFiles) throw new Error('本次任务最多授权 4 个附件。')
    for (const file of files) {
      if (!validSkillName(file.name)) throw new Error('文件名须以文字、数字、_ 或 - 开头，最多 100 字，使用小写扩展名。')
      if (!file.size || file.size > maxSkillBytes) throw new Error(`${file.name} 为空或超过 256 KiB。`)
    }
    change(choice, [...(choice.attachments ?? []), ...files.map(file => ({ file, source }))])
  }
  function browse(action: (signal: AbortSignal) => Promise<void>) {
    run(async () => {
      const request = new AbortController()
      controller.current = request
      await action(request.signal)
    })
  }
  return <fieldset disabled={locked}>
    <strong>本次授权附件（{count}/{maxSkillFiles}）</strong>
    <p>附件仅用于下一次发送时选定的版本，移除版本会清除附件及授权。支持 UTF-8 的 txt、md、json、简单 csv，每个不超过 256 KiB。</p>
    {count > 0 && <p>默认仅供审核脚本使用，模型只能看到文件名、大小等元数据。勾选后，模型读取时，授权附件的明文（每个最多前 4 KiB）将发送至企业所用模型，并可能保留在会话上下文中。</p>}
    {chosen.map(choice => {
      const id = choice.revision_id
      const files = choice.attachments ?? []
      const folder = picker?.version === id ? picker.folder : undefined
      const open = (list: SkillWorkspace) => browse(async signal => {
        const next = await list(signal)
        if (!signal.aborted) setPicker({ version: id, folder: next })
      })
      return <article key={id}>
        <strong>{choice.name} · v{choice.version}</strong>
        {files.map(({ file, source, modelReadable }, index) => <div className={css.fileRow} key={`${index}-${file.name}`}>
          <div>
            <span>{source} · {file.name}（{file.size} 字节）</span>
            <label>
              <input type="checkbox" checked={modelReadable === true} disabled={choice.allow_input === false}
                aria-label={`同意模型本次读取 ${choice.name} v${choice.version} 的附件 ${file.name} 明文`}
                onChange={event => {
                  const checked = event.currentTarget.checked
                  change(choice, files.map((item, i) => i === index ? { ...item, modelReadable: checked } : item))
                }} /> 同意本次向企业所用模型发送此附件明文（可选）
            </label>
          </div>
          <button type="button" aria-label={`移除附件 ${file.name}`}
            onClick={() => change(choice, files.filter((_, i) => i !== index))}>移除</button>
        </div>)}
        {choice.allow_input === false ? <p>此版本未开放附件。</p> : <>
          <label>从本地上传至 {choice.name} · v{choice.version}
            <input type="file" accept=".txt,.md,.json,.csv" multiple disabled={count >= maxSkillFiles}
              onChange={event => {
                const picked = Array.from(event.target.files ?? [])
                event.target.value = ''
                if (picked.length) run(async () => add(choice, picked, '本地'))
              }} />
          </label>
          {workspace && <button type="button" disabled={!folder && count >= maxSkillFiles} aria-expanded={!!folder}
            onClick={() => folder ? setPicker(undefined) : open(workspace)}>{folder ? '收起工作区' : '从当前工作区选择'}</button>}
          {folder && <div className={css.files}>
            <div className={css.fileRow}><strong>{folder.label}</strong>
              {folder.parent && <button type="button" onClick={() => { if (folder.parent) open(folder.parent) }}>上一级</button>}
            </div>
            {!folder.entries.length && <p>此目录没有可选的文件或子目录。</p>}
            {folder.entries.map(entry => <div key={entry.name} className={css.fileRow}>
              <span>{entry.name}</span>
              {'open' in entry ? <button type="button" onClick={() => open(entry.open)}>打开目录</button>
                : <button type="button" disabled={count >= maxSkillFiles} aria-label={`选择 ${entry.name}`}
                  onClick={() => browse(async signal => {
                    const file = await entry.download(signal)
                    if (!signal.aborted) add(choice, [file], '工作区')
                  })}>选择文件</button>}
            </div>)}
            {folder.truncated && <p>目录条目过多，仅显示部分内容。</p>}
          </div>}
        </>}
      </article>
    })}
  </fieldset>
}
