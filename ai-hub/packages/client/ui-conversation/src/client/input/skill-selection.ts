// Single-use selection. Keep File objects out of draft storage, history and prompt parts.
export type SkillAttachment = { file: File; source: '本地' | '工作区'; modelReadable?: boolean }
export type SkillChoice = {
  skill_id: string
  revision_id: string
  name: string
  version: number
  allow_input?: boolean
  attachments?: readonly SkillAttachment[]
}
const empty: readonly SkillChoice[] = []
let current: { session: string; choices: readonly SkillChoice[] } | undefined
const listeners = new Set<() => void>()
export function watchSkills(fn: () => void) {
  listeners.add(fn)
  return () => { listeners.delete(fn) }
}
export function selectedSkills(session: string) {
  return current?.session === session ? current.choices : empty
}
export function selectSkills(session: string, choices: readonly SkillChoice[]) {
  current = choices.length ? { session, choices } : undefined
  for (const notify of listeners) notify()
}
export function takeSkills(session: string) {
  const selected = selectedSkills(session)
  if (!selected.length) return undefined
  selectSkills(session, empty)
  return {
    selected: selected.map(choice => choice.revision_id),
    attachments: selected.flatMap(choice => (choice.attachments ?? []).map(({ file, modelReadable }) => ({
      versionId: choice.revision_id, file, modelReadable: modelReadable === true,
    }))),
  }
}
