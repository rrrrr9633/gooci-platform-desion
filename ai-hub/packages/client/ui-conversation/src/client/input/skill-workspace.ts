import type { ClientRemote } from '@deepseek-ai/dsh-api-remotes/client'
import type { SessionId } from '@deepseek-ai/dsh-session/types'
import { decodeBytes, maxSkillBytes, validSkillName } from './skill-exchange.ts'

export interface SkillDirectory {
  readonly label: string
  readonly parent?: (signal: AbortSignal) => Promise<SkillDirectory>
  readonly truncated: boolean
  readonly entries: readonly (
    | { name: string; open: (signal: AbortSignal) => Promise<SkillDirectory> }
    | { name: string; download: (signal: AbortSignal) => Promise<File> }
  )[]
}
export type SkillWorkspace = (signal: AbortSignal) => Promise<SkillDirectory>

// Same employee Remote as the sidebar. Only issue reads for children returned by
// the scoped listing; the picker has no API accepting arbitrary paths or URLs.
export function skillWorkspace(sessionId: SessionId, remote: () => ClientRemote): SkillWorkspace {
  const directory = (parts: readonly string[]): SkillWorkspace => async signal => {
    const relative = parts.join('/')
    const listing = await remote().workspaceFiles.list(sessionId, relative || '.', signal)
    if (!listing.ok || listing.value.path !== relative) throw new Error('当前工作区目录不可用。')
    const entries: SkillDirectory['entries'][number][] = []
    for (const { name, type, size } of listing.value.entries) {
      if (!name || name === '.' || name === '..' || /[/\\:\0]/u.test(name)) continue
      const child = [...parts, name]
      if (type === 'directory') entries.push({ name, open: directory(child) })
      else if (type === 'file' && validSkillName(name) && (size === undefined || (size > 0 && size <= maxSkillBytes))) {
        entries.push({ name, async download(readSignal) {
          const result = await remote().workspaceFiles.readAll(sessionId, child.join('/'), readSignal)
          if (!result.ok || !result.value.eof || result.value.offset !== 0) throw new Error('无法完整下载此文件，请重新选择。')
          const bytes = decodeBytes(result.value.data)
          if (result.value.bytes !== undefined && result.value.bytes !== bytes.length) throw new Error('文件已变化，请重新选择。')
          return new File([bytes], name)
        } })
      }
    }
    return { label: relative || '当前工作区', entries, truncated: listing.value.truncated,
      ...(parts.length ? { parent: directory(parts.slice(0, -1)) } : {}) }
  }
  return directory([])
}
