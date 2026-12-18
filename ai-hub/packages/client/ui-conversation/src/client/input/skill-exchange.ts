import type { takeSkills } from './skill-selection.ts'

export const maxSkillFiles = 4
export const maxSkillBytes = 262144
export function validSkillName(name: string) {
  return name.length <= 100 && /^[\p{L}\p{N}_-][\p{L}\p{N} _()-]*\.(txt|md|json|csv)$/u.test(name)
    && !/^(con|prn|aux|nul|com[0-9]|lpt[0-9]) *\./i.test(name)
}

// Use the same guarded fetch as /gooci/skills. The classic employee page supplies
// x-classic-page; employee/tenant identity and the exchange channel stay server-side.
export async function skillPost<T>(route: '/gooci/skills' | '/gooci/skill-exchange', body: object, signal?: AbortSignal): Promise<T> {
  const res = await fetch(route, {
    method: 'POST', credentials: 'same-origin', mode: 'same-origin', redirect: 'error', cache: 'no-store',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal: signal ?? null,
  })
  const data = await res.json().catch(() => null)
  if (!res.ok || data == null || data.success === false || data.ok === false || data.error) {
    throw new Error(typeof data?.message === 'string' ? data.message : '智能体请求失败，请刷新后重试。')
  }
  return data as T
}

type ExchangeRequest =
  | { action: 'prepare'; taskId: string; payload: { selected: string[] } }
  | { action: 'attach'; taskId: string; versionId: string; payload: { files: { name: string; base64: string; modelReadable?: boolean }[] } }
  | { action: 'finish'; taskId: string; payload: Record<string, never> }
  | { action: 'artifacts' | 'pending'; payload: Record<string, never> }
  | { action: 'preview' | 'download' | 'confirm' | 'cancel'; payload: { id: string } }

export async function exchange<T>(sessionId: string, request: ExchangeRequest, signal?: AbortSignal) {
  const result = await skillPost<T>('/gooci/skill-exchange', { sessionId, ...request }, signal)
  if (!result || typeof result !== 'object' || 'message' in result) {
    throw new Error(result && typeof result === 'object' && 'message' in result && typeof result.message === 'string'
      ? result.message : '智能体返回结果无效。')
  }
  return result
}

export function decodeBytes(base64: string) {
  if (!base64 || base64.length > 349528) throw new Error('文件大小无效。')
  const bytes = Uint8Array.from(atob(base64), char => char.charCodeAt(0))
  if (bytes.length > maxSkillBytes) throw new Error('文件超过 256 KiB。')
  return bytes
}

async function encodeFile(file: File) {
  if (!validSkillName(file.name) || !file.size || file.size > maxSkillBytes) throw new Error('附件名称或大小无效。')
  const bytes = new Uint8Array(await file.arrayBuffer())
  let binary = ''
  for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192))
  return { name: file.name, base64: btoa(binary) }
}

export async function prepareSkillFiles(sessionId: string, taskId: string, selection: NonNullable<ReturnType<typeof takeSkills>>, signal?: AbortSignal) {
  const { selected, attachments } = selection
  const prepared = await exchange<{ prepared?: boolean; taskId?: string }>(sessionId, {
    action: 'prepare', taskId, payload: { selected },
  }, signal)
  if (prepared.prepared === false || (prepared.taskId !== undefined && prepared.taskId !== taskId)) {
    throw new Error('附件授权任务不匹配，未发送。')
  }
  for (const { file, versionId, modelReadable } of attachments) {
    signal?.throwIfAborted()
    const encoded = await encodeFile(file)
    const payload = { files: [modelReadable === true ? { ...encoded, modelReadable: true } : encoded] }
    const result = await exchange<{ ids: string[] }>(sessionId, { action: 'attach', taskId, versionId, payload }, signal)
    if (!Array.isArray(result.ids) || result.ids.length !== 1 || !result.ids[0]) throw new Error('附件授权失败，未发送。')
  }
  signal?.throwIfAborted()
}

// Cancellation of the original submission must not also cancel its cleanup.
export async function finishSkillFiles(sessionId: string, taskId: string) {
  await exchange(sessionId, { action: 'finish', taskId, payload: {} }).catch(() => undefined)
}
