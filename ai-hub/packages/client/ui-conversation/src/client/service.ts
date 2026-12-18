/**
 * Scope-addressed conversation send, cancel, and history orchestration.
 *
 * Scope addressing rides the cordis Service tracker: property access through
 * `ctx.conversation` rebinds `this.ctx` to the caller's context, so methods
 * read the session tag with `scopeOf`. Mutable state must remain reachable
 * through one property read; assignment through the tracker proxy and `#`
 * private fields bypass that rebinding.
 */
import { takeSkills } from './input/skill-selection.ts'
import { finishSkillFiles, prepareSkillFiles } from './input/skill-exchange.ts'
import { Service } from '@deepseek-ai/cordis'
import type { Context } from '@deepseek-ai/cordis'
import { randomUUID } from '@deepseek-ai/dsh-util-crypto'
// Type-only imports: a plugin-to-plugin value import is a bundle purity
// error, so scope resolution goes through the sessions service (scopeOf
// method) instead of the standalone helper.
import type {
  ISessions, PendingSubmissionRetirement, SessionFace,
} from '@deepseek-ai/dsh-api-session-controller/client'
import type {} from '@deepseek-ai/dsh-client-file-upload/client'
import type { SessionId } from '@deepseek-ai/dsh-session/types'
import type { ImageMediaType } from '@deepseek-ai/dsh-attachment'
import { createSnapshotStore } from '@deepseek-ai/dsh-client-store'
import type { SnapshotStore } from '@deepseek-ai/dsh-client-store'
import type {
  ComposerAttachment, ComposerFileAttachment, ComposerImageAttachment, DraftFileUpload,
} from './contract/slots.ts'
import type { QueueAction, QueueItemId } from './contract/queue.ts'
import type { ComposerBlocks } from './contract/composer-blocks.ts'
import type {
  DraftAttachmentId, DraftAttachmentSerializationResult, SessionInputResolver, SubmitAttachment, SubmitOutcome,
} from './contract/input.ts'
import type { InputSubmitMode } from './contract/composer-submission.ts'

/**
 * The outward conversation face (`ctx.conversation`): the scope-addressed
 * verbs and the input registry other plugins may reach — and exactly what a
 * test fake must supply.
 */
export interface IConversation {
  /** The per-session input machine registry (SessionInputResolver face). */
  readonly input: SessionInputResolver
  /**
   * The per-session composer-block registry: how a plugin the composer
   * cannot import makes a session's input inert with its own reason.
   */
  readonly blocks: ComposerBlocks
  /**
   * Send a prompt into the caller scope's session (queued turn).
   * @param text - prompt text, sent verbatim as one text block.
   * @returns completion; business failures reject (and land in promptError).
   */
  send(text: string): Promise<void>
  /**
   * Apply one edit, remove, or Steer operation to a pending queue occurrence.
   * @param itemId - agent-owned inbox occurrence identity.
   * @param action - requested queue operation.
   * @returns completion; converged QueueDock races resolve, while other failures reject.
   */
  updateQueue(itemId: QueueItemId, action: QueueAction): Promise<void>
  /**
   * Cancel the scoped session's in-flight turn while preserving its pending Queue.
   * @returns completion; failures reject as in send.
   */
  cancel(): Promise<void>
  /**
   * Pull one older history page for the scoped session.
   * @returns completion of the page pull.
   */
  loadOlder(): Promise<void>
}

/** Create one browser-only image draft descriptor; only its id enters input state. */
function browserDraftAttachment(file: File): ComposerImageAttachment {
  return {
    kind: 'image',
    id: randomUUID() as DraftAttachmentId,
    previewUrl: URL.createObjectURL(file),
    file,
  }
}

/**
 * Fill the draft's intrinsic dimensions once the browser parses the image
 * header (a metadata read off the preview URL, not a full decode). Failures
 * and non-browser runtimes leave them absent — consumers size those images
 * from CSS constraints instead. The descriptors stay registry-owned; submit
 * reads the dimensions into an immutable echo snapshot, so this late write
 * does not require a store notification.
 */
function probeDimensions(attachment: ComposerImageAttachment): void {
  if (typeof Image !== 'function') return
  const probe = new Image()
  probe.onload = () => {
    attachment.width = probe.naturalWidth
    attachment.height = probe.naturalHeight
  }
  probe.src = attachment.previewUrl
}

/** Give the echo one paint opportunity without letting a throttled frame clock block admission. */
function nextPaint(): Promise<void> {
  return new Promise((resolve) => {
    if (typeof requestAnimationFrame === 'function') {
      if (typeof document !== 'undefined' && document.visibilityState === 'hidden') {
        setTimeout(resolve, 0)
        return
      }
      let settled = false
      const finish = () => {
        if (settled) return
        settled = true
        clearTimeout(fallback)
        setTimeout(resolve, 0)
      }
      const fallback = setTimeout(finish, 100)
      requestAnimationFrame(finish)
    } else {
      setTimeout(resolve, 0)
    }
  })
}

/** Native canonical base64 of one browser image (FileReader data-URL encode; no main-thread byte loop). */
function base64ImageOf(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const url = reader.result as string
      resolve(url.slice(url.indexOf(',') + 1))
    }
    reader.onerror = () => {
      reject(reader.error ?? new Error('conversation: image read failed'))
    }
    reader.readAsDataURL(file)
  })
}

/** Unsupported browser-declared image type, localized by the UI boundary. */
export class UnsupportedImageMediaTypeError extends Error {
  /** Browser-declared MIME value, possibly empty. */
  readonly mediaType: string

  /** @param mediaType - Browser-declared MIME value, possibly empty. */
  constructor(mediaType: string) {
    super(`unsupported image media type: ${mediaType || '(empty)'}`)
    this.name = 'UnsupportedImageMediaTypeError'
    this.mediaType = mediaType
  }
}

/** Scope-addressed conversation service (root singleton, provided as `conversation`). */
export class ConversationController extends Service implements IConversation {
  /** The per-session input machine registry (SessionInputResolver face). */
  readonly input: SessionInputResolver
  /** The per-session composer-block registry. */
  readonly blocks: ComposerBlocks
  /** Live upload state per file-kind draft; images never appear here. */
  readonly fileUploads: SnapshotStore<Record<string, DraftFileUpload>> = createSnapshotStore<Record<string, DraftFileUpload>>({})
  private readonly draftAttachments = new Map<DraftAttachmentId, ComposerAttachment>()
  private readonly fileUploadOperations = new Map<DraftAttachmentId, {
    readonly controller: AbortController
    readonly done: Promise<void>
  }>()
  private readonly pendingFileUploads = new Set<Promise<void>>()
  private readonly fileUploadQueue: Array<{
    readonly run: () => Promise<void>
    readonly settle: () => void
  }> = []
  private activeFileUploads = 0
  private readonly maxConcurrentFileUploads: number

  /**
   * @param ctx - owning root context (the plugin apply context; the service
   * registers itself and follows that fiber's lifetime).
   * @param config - carries the SessionInputResolver and composer-block registry
   * constructed by the plugin apply (the same instances the slot inject
   * factories close over).
   */
  constructor(ctx: Context, config: {
    input: SessionInputResolver
    blocks: ComposerBlocks
    maxConcurrentFileUploads: number
  }) {
    super(ctx, 'conversation')
    this.input = config.input
    this.blocks = config.blocks
    this.maxConcurrentFileUploads = config.maxConcurrentFileUploads
    ctx.effect(() => async () => {
      const operations = [...this.fileUploadOperations.values()]
      for (const operation of operations) operation.controller.abort()
      await Promise.allSettled([...this.pendingFileUploads])
      this.fileUploadOperations.clear()
      this.fileUploadQueue.length = 0
      for (const attachment of this.draftAttachments.values()) {
        if (attachment.kind === 'image') revokePreview(attachment.previewUrl)
      }
      this.draftAttachments.clear()
      this.fileUploads.set({})
    }, 'conversation draft attachments')
  }

  /**
   * Send a prompt into the scoped session. Business failures also land in the
   * session snapshot's promptError (object-layer state); the rejection here
   * exists for caller choreography (the composer restores the draft on it).
   * @param text - prompt text, sent verbatim as one text block.
   */
  async send(text: string): Promise<void> {
    const session = await this.developmentSession(this.scopedSession('send'), text)
    const result = await session.prompt([{ type: 'text', text }], 'queue')
    if (!result.ok) throw new Error(`conversation.send failed: ${result.error.code}: ${result.error.message}`)
  }

  /** Resolve a verified workspace before admitting a root prompt. A failed switch never prompts the source. */
  private async developmentSession(source: SessionFace, text: string, signal?: AbortSignal): Promise<SessionFace> {
    if (typeof document === 'undefined' || source.getSnapshot().subagent != null) return source
    const sessions = this.ctx.get('sessions') as ISessions | undefined
    const cwd = sessions?.list?.getSnapshot().byId[source.sessionId]?.cwd
    const active = cwd?.replaceAll('\\', '/').match(/\/.gooci-plants\/([a-f0-9-]{36})$/u)?.[1]
    const value = text.trim().normalize('NFKC')
    const verb = value.match(/^(?:请你?|麻烦|帮我(?:们)?|给我(?:们)?|直接|现在|我要|我想要?|我需要|为我(?:们)?|我们|公司|需要|想要?|希望|你|在中台|[,\s]|我(?=开发(?:一个|个|一套|套)))*(创建|新建|搭建|开发|制作|构建|做|打开|进入|继续开发)/u)?.[1]
    // Classify the action, not the feature list: "开发 MES 平台，需要报表和报价管理" is a request.
    const subject = value.split(/[,。;!\n]/u).find(part => verb && part.includes(verb)) ?? ''
    const consultation = /[?？]|[吗么呢][。!\s]*$|如何|怎么|能否|是否|可否|可不可以|需要什么|哪些|有什么|咨询|教程|示例|举例|假如|假设|暂不|不要|别建|别创|不建|先不|仅(?:讨论|解释|整理)|只[是做需]|整理需求|需求整理|定制需求|需求池|需求文档|多少钱|多久/u.test(value)
      || /(?:系统|应用|平台|项目|软件)(?:的)?(?:介绍|说明|方案|建议|计划|分析|文档|评估|报价|教程|流程|步骤|可行性|设计图|报告|需求书|大概|要多久)/u.test(subject)
    const goal = verb && !consultation && /系统|项目|应用|平台|软件|\b(?:MES|ERP|CRM|WMS|QMS|OA)\b/iu.test(subject) ? value : ''
    if (!active && !goal) return source
    const frame = document.getElementById('workbench-main')
    if (!active && !frame) return source
    if (!sessions || !frame?.hasAttribute('data-gooci-development')) throw new Error('工作台员工身份尚未确认，未发送开发请求。')
    const intent = /^(?:打开|进入|继续开发)$/u.test(verb ?? '') ? 'open' : 'create'
    const named = goal.match(/(?:缩写|代号|编码|简称|项目名|代码)\s*(?:为|是|:)?\s*([A-Za-z][A-Za-z0-9_]{0,31})(?![A-Za-z0-9_])/u)?.[1]
    const codes = goal ? subject.match(/(?<![A-Za-z0-9_])(?:EXT_)?[A-Za-z][A-Za-z0-9_]{0,31}(?![A-Za-z0-9_])/gu) : null
    const office = /办公用品.{0,12}领用/u.test(goal) || /\bOFFICE\b/iu.test(goal)
    let code = (named ?? (codes?.length === 1 ? codes[0] : office ? 'OFFICE' : undefined))?.toUpperCase().replace(/^EXT_/, '')
    // Stable short names make retries idempotent. Never send employee prompts to the registry.
    if (goal && !code && intent === 'create') {
      const title = subject.slice(subject.indexOf(verb!) + verb!.length).replace(/^\s*(?:一个|一套|一款|个|套|款)?/u, '').replace(/\s+/gu, '')
      const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(title))
      code = 'APP_' + Array.from(new Uint8Array(digest, 0, 8), n => n.toString(16).padStart(2, '0')).join('').toUpperCase()
    }
    const denied = () => {
      const message = '当前权限不足，请联系管理员在 OPS 为你开启「自研系统」权限。普通 AI 对话仍可使用。'
      // Keep the denial visible in the conversation even when the composer suppresses rejected drafts.
      if (typeof document.createElement === 'function' && typeof frame.prepend === 'function') {
        document.getElementById('gooci-development-notice')?.remove()
        const notice = document.createElement('div')
        notice.id = 'gooci-development-notice'
        notice.setAttribute('role', 'alert')
        notice.style.cssText = 'padding:12px 16px;background:#fff7e6;color:#794300;font-size:14px;line-height:1.6;z-index:2;flex:none'
        notice.textContent = message
        const dismiss = document.createElement('button')
        dismiss.type = 'button'
        dismiss.textContent = '关闭'
        dismiss.style.marginLeft = '12px'
        dismiss.onclick = () => notice.remove()
        notice.append(dismiss)
        frame.prepend(notice)
        setTimeout(() => notice.remove(), 15000)
      }
      return new Error(message)
    }
    if (goal && (!code || !/^[A-Z][A-Z0-9_]{0,31}$/.test(code)) && !(active && intent === 'open' && !code)) {
      const access = await fetch('/gooci/session', { credentials: 'same-origin', cache: 'no-store', redirect: 'error', signal: signal ?? null })
      if (!access.ok || !(await access.json()).modules?.includes('PLANT_MANAGEMENT')) throw denied()
      throw new Error('请告诉我需要打开的项目缩写，例如「打开 MES 系统」。')
    }
    document.getElementById('gooci-development-notice')?.remove()
    // Only an affirmative storage requirement selects a template. Do not forward prompt text to the registry.
    const relational = intent === 'create' && (
      /(?:^|[,。;\s]|系统|应用|项目|平台)(?:需要|使用|采用|要求|启用)?\s*关系型(?:数据库|持久化|存储|项目|系统|应用)(?:[。!;,\s]|$)/u.test(goal)
      || /^(?:新建|创建|开发)(?:一个|一套)?关系型(?:项目|系统|应用|平台)(?:[。!;,\s]|$)/u.test(goal)
    ) && !/不|无须|无需|免用|禁止|避免|别用|暂|待定|未定|以后|后续|可选|考虑|或者|静态|声明式|纯前端|现有|已有|沿用|复用|迁移|达梦|人大金仓|数据库引擎[:为是]|mysql|mariadb|postgres|\bpg\b|sqlite|oracle|sql\s*server|mssql|tidb|db2|oceanbase|gauss|mongo|redis|clickhouse|duckdb|\bh2\b/iu.test(goal)
    const response = await fetch('/gooci/plants/develop', {
      method: 'POST', credentials: 'same-origin', redirect: 'error',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(code ? { shortName: code, intent, ...(relational ? { persistence: 'relational' } : {}) } : { id: active }),
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(15000)]) : AbortSignal.timeout(15000),
    })
    if (response.status === 403) throw denied()
    if (!response.ok) {
      const hint = response.status === 409 ? await this.developmentConflict(response) : ''
      throw new Error(`工作台未确认可开发项目（${response.status}），未发送请求。${hint}`)
    }
    const project: unknown = await response.json()
    if (!project || typeof project !== 'object' || !('id' in project) || typeof project.id !== 'string'
      || !/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(project.id)
      || (code ? !('appCode' in project) || project.appCode !== `EXT_${code}` : project.id !== active)
      || !('workspacePath' in project) || typeof project.workspacePath !== 'string'
      || !project.workspacePath.replaceAll('\\', '/').endsWith(`/.gooci-plants/${project.id}`)) {
      throw new Error('项目工作区回执不匹配，未发送开发请求。')
    }
    const requireAdmission = () => {
      signal?.throwIfAborted()
      if (document.getElementById('workbench-main') !== frame || !frame.hasAttribute('data-gooci-development')) {
        throw new Error('工作台员工身份已变化，未发送开发请求。')
      }
    }
    requireAdmission()
    if (code) window.dispatchEvent(new Event('gooci:plants-changed'))
    if (cwd === project.workspacePath) return source
    if (!code) throw new Error('项目会话目录已变化，未发送请求。')
    type WorkspaceId = NonNullable<NonNullable<Parameters<ISessions['create']>[0]>['workspaceId']>
    const workspaces = this.ctx.get('workspaces') as { create(input: { path: string }): Promise<{ path: string; workspaceId: WorkspaceId }> } | undefined
    const workspace = await workspaces?.create({ path: project.workspacePath })
    requireAdmission()
    if (!workspace || workspace.path !== project.workspacePath || typeof workspace.workspaceId !== 'string'
      || !workspace.workspaceId || workspace.workspaceId.trim() !== workspace.workspaceId) {
      throw new Error('无法打开已核验的项目工作区。')
    }
    // The manager sends only workspaceId to the Host. The verified path seeds the local summary for follow-up prompts.
    const id = await sessions.create({ workspaceId: workspace.workspaceId, cwd: workspace.path })
    requireAdmission()
    const summary = sessions.list.getSnapshot().byId[id]
    if (!summary || id === source.sessionId || (summary.cwd !== undefined && summary.cwd !== workspace.path)) {
      throw new Error('会话目录不匹配，已停止发送。')
    }
    sessions.open(id)
    const target = sessions.binding(id)?.session
    if (!target || target.sessionId !== id || target.getSnapshot().subagent != null) throw new Error('项目会话未就绪。')
    return target
  }

  /** Only exact, known conflicts select a local hint. Never include server text in a draft error. */
  private async developmentConflict(response: Response): Promise<string> {
    const body: unknown = await response.json().catch(() => undefined)
    if (!body || typeof body !== 'object' || !('message' in body)) return ''
    switch (body.message) {
      case '项目缩写不唯一，请核对项目': return '项目简称重复，请在工作台核对项目。'
      case '工作台登记与项目不符': return '项目登记不一致，请联系管理员核对。'
      case '该项目当前不可开发，未修改项目状态': return '请在工作台确认项目处于草稿、已退回或已下线状态。'
      case '项目工作区不可用': return '请联系管理员检查项目工作区。'
      case '该模块代码暂不可用': return '项目简称暂不可用，请换一个简称重试。'
      case '工作台项目编号不可用': return '请联系管理员核对工作台项目编号。'
      default: return ''
    }
  }

  /**
   * Submit ordered draft attachments with text through one host admission. A local
   * submission echo enters the session snapshot synchronously; serialization
   * and the prompt round-trip start after the browser can paint it. On the
   * echo's observed retirement seeds admitted image previews into the durable
   * cache and removes every attachment from the draft registry. On failure,
   * every attachment remains registered so the composer can restore it.
   * @param session - target session.
   * @param text - serialized prompt text.
   * @param attachmentIds - ordered draft-local attachment ids.
   * @param mode - queue or steer delivery selected by composer policy.
   * @param signal - optional cancellation for the complete Host admission.
   * @returns the Host admission outcome; local attachment preparation failures reject.
   */
  async sendSession(
    session: SessionFace,
    text: string,
    attachmentIds: readonly DraftAttachmentId[],
    mode: InputSubmitMode,
    signal?: AbortSignal,
  ): Promise<SubmitOutcome> {
    const attachments = this.resolveDraftAttachments(attachmentIds)
    if (attachments.length !== attachmentIds.length) {
      throw new Error('conversation.sendSession: one or more draft attachments are no longer available')
    }
    const uploads = this.fileUploads.getSnapshot()
    const uploadFor = (attachment: ComposerFileAttachment): Extract<DraftFileUpload, { status: 'ready' }> => {
      const upload = uploads[attachment.id]
      if (upload === undefined || upload.status !== 'ready') {
        throw new Error('conversation.sendSession: one or more files have not finished uploading')
      }
      return upload
    }
    const pendingAttachments = attachments.map(attachment => attachment.kind === 'image'
      ? {
        type: 'image' as const,
        value: {
          previewUrl: attachment.previewUrl,
          ...(attachment.file.name === '' ? {} : { name: attachment.file.name }),
          ...(attachment.width === undefined ? {} : { width: attachment.width }),
          ...(attachment.height === undefined ? {} : { height: attachment.height }),
        },
      }
      : { type: 'file' as const, value: uploadFor(attachment).file })
    const serializeAttachments = (): Promise<Parameters<SessionFace['prompt']>[0]> => Promise.all(
      attachments.map(async attachment => attachment.kind === 'image'
        ? { type: 'image' as const, ...await this.encodeImage(attachment.file) }
        : { type: 'file' as const, receiptId: uploadFor(attachment).receiptId }),
    )
    const selection = takeSkills(session.sessionId)
    const revisions = selection?.selected
    if (revisions || (typeof document !== 'undefined' && document.querySelector('meta[name="gooci-managed-models"]'))) mode = 'queue'
    // Ordinary drafts must register the optimistic echo before returning to the input shell.
    if (typeof document !== 'undefined' && (document.getElementById('workbench-main')
      || this.ctx.get('sessions')?.list?.getSnapshot().byId[session.sessionId]?.cwd?.includes('.gooci-plants'))) {
      const original = session
      session = await this.developmentSession(original, text, signal)
      if (original !== session) mode = 'queue'
    }
    const snapshot = session.getSnapshot()
    if (selection?.attachments.length && snapshot.subagent !== null) {
      throw new Error('子会话不支持本次授权附件，未发送。')
    }
    if (snapshot.subagent !== null) {
      const uploaded = await serializeAttachments()
      const content = [...uploaded, ...(text === '' ? [] : [{ type: 'text' as const, text }])]
      const result = await session.prompt(content, mode, signal)
      return result.ok ? { kind: 'success' } : { kind: 'error' }
    }
    let finishRetirement: ((retirement: PendingSubmissionRetirement) => void) | undefined
    const retirement = attachments.length === 0
      ? undefined
      : new Promise<PendingSubmissionRetirement>((resolve) => { finishRetirement = resolve })
    const submission = session.beginSubmission({
      mode,
      text,
      attachments: pendingAttachments,
      onRetire: (settlement) => {
        this.settleSubmittedAttachments(session.sessionId, attachments, settlement)
        finishRetirement?.(settlement)
      },
    })
    // This UUID already travels as requestId -> source.rpcId. The agent must
    // reuse that exact id for selection.task on a selected-skill turn.
    const taskId = submission.requestId
    let preparing = false
    let accepted = false
    try {
      await nextPaint()
      const uploaded = await serializeAttachments()
      const content = [...uploaded, ...(text === '' ? [] : [{ type: 'text' as const, text }])]
      if (selection?.attachments.length) {
        preparing = true
        await prepareSkillFiles(session.sessionId, taskId, selection, signal)
      }
      const result = await session.prompt(content, mode, signal, taskId, revisions)
      if (!result.ok) return { kind: 'error' }
      // Host admission transfers ownership; UI retirement is not task completion.
      accepted = true
      if (retirement !== undefined && (await retirement).reason !== 'observed') return { kind: 'error' }
      return { kind: 'success' }
    } catch (error) {
      submission.abandon()
      throw error
    } finally {
      if (preparing && !accepted) await finishSkillFiles(session.sessionId, taskId)
    }
  }

  /**
   * Create runtime-only draft attachments. Files whose browser MIME is an
   * accepted image type become image drafts (object URL preview, bytes sent
   * with the prompt); every other file becomes a file draft whose background
   * upload starts immediately and remains owned by this service across Session
   * navigation until completion or explicit removal.
   * @param sessionId - target Agent-scope identity.
   * @param files - browser files to register.
   * @returns ordered draft descriptors.
   */
  createDrafts(sessionId: SessionId, files: readonly File[]): readonly ComposerAttachment[] {
    return files.map((file) => {
      if (isImageMediaType(file.type)) {
        const attachment = browserDraftAttachment(file)
        this.draftAttachments.set(attachment.id, attachment)
        probeDimensions(attachment)
        return attachment
      }
      const attachment: ComposerFileAttachment = {
        kind: 'file',
        id: randomUUID() as DraftAttachmentId,
        file,
      }
      this.draftAttachments.set(attachment.id, attachment)
      this.beginFileUpload(sessionId, attachment)
      return attachment
    })
  }

  /**
   * Restart one failed file upload.
   * @param sessionId - target Agent-scope identity.
   * @param id - draft attachment id whose upload previously failed.
   */
  retryFileUpload(sessionId: SessionId, id: DraftAttachmentId): void {
    const attachment = this.draftAttachments.get(id)
    if (attachment === undefined || attachment.kind !== 'file') return
    if (this.fileUploads.getSnapshot()[id]?.status !== 'error') return
    this.beginFileUpload(sessionId, attachment)
  }

  /**
   * Stage carried file drafts again for a new Session.
   * @param sessionId - target Agent-scope identity after a Workspace switch.
   * @param ids - carried draft attachment ids.
   */
  rebindDraftFiles(sessionId: SessionId, ids: readonly DraftAttachmentId[]): void {
    for (const id of ids) {
      const attachment = this.draftAttachments.get(id)
      if (attachment?.kind === 'file') this.beginFileUpload(sessionId, attachment)
    }
  }

  private beginFileUpload(sessionId: SessionId, attachment: ComposerFileAttachment): void {
    this.fileUploadOperations.get(attachment.id)?.controller.abort()
    const controller = new AbortController()
    this.fileUploads.update((draft) => {
      draft[attachment.id] = { status: 'uploading', loaded: 0 }
    })
    let settle!: () => void
    const done = new Promise<void>((resolve) => { settle = resolve })
    this.fileUploadOperations.set(attachment.id, { controller, done })
    this.pendingFileUploads.add(done)
    void done.then(() => { this.pendingFileUploads.delete(done) })
    const run = async (): Promise<void> => {
      try {
        if (controller.signal.aborted
          || this.fileUploadOperations.get(attachment.id)?.controller !== controller) return
        const result = await this.ctx.fileUpload.upload(
          sessionId,
          attachment.file,
          attachment.file.name === '' ? undefined : attachment.file.name,
          controller.signal,
          (progress) => {
            if (this.fileUploadOperations.get(attachment.id)?.controller !== controller) return
            this.fileUploads.update((draft) => {
              if (!(attachment.id in draft)) return
              draft[attachment.id] = {
                status: 'uploading',
                loaded: progress.loaded,
                ...(progress.total === undefined ? {} : { total: progress.total }),
              }
            })
          },
        )
        if (this.fileUploadOperations.get(attachment.id)?.controller !== controller) return
        this.fileUploads.update((draft) => {
          if (!(attachment.id in draft)) return
          draft[attachment.id] = result.ok
            ? { status: 'ready', receiptId: result.value.receiptId, file: result.value.file }
            : { status: 'error', message: result.error.message }
        })
      } catch (error) {
        if (this.fileUploadOperations.get(attachment.id)?.controller !== controller) return
        this.fileUploads.update((draft) => {
          if (!(attachment.id in draft)) return
          draft[attachment.id] = {
            status: 'error',
            message: error instanceof Error ? error.message : String(error),
          }
        })
      } finally {
        if (this.fileUploadOperations.get(attachment.id)?.controller === controller) {
          this.fileUploadOperations.delete(attachment.id)
        }
      }
    }
    this.fileUploadQueue.push({ run, settle })
    this.pumpFileUploads()
  }

  /** Start queued upload Workers until the configured concurrency is occupied. */
  private pumpFileUploads(): void {
    while (this.activeFileUploads < this.maxConcurrentFileUploads) {
      const task = this.fileUploadQueue.shift()
      if (task === undefined) return
      this.activeFileUploads += 1
      void task.run().finally(() => {
        this.activeFileUploads -= 1
        task.settle()
        this.pumpFileUploads()
      })
    }
  }

  /**
   * Resolve ordered input-state ids to runtime-owned draft attachments.
   * @param ids - draft attachment ids.
   * @returns descriptors that remain live, in requested order.
   */
  resolveDraftAttachments(ids: readonly DraftAttachmentId[]): readonly ComposerAttachment[] {
    const attachments: ComposerAttachment[] = []
    for (const id of ids) {
      const attachment = this.draftAttachments.get(id)
      if (attachment !== undefined) attachments.push(attachment)
    }
    return attachments
  }

  /**
   * Serialize ordered draft attachments to command-submit wire payloads without
   * sending or releasing them. Images are encoded; generic files cite receipts
   * from their completed background uploads and never reread browser bytes.
   * @param attachmentIds - ordered draft-local attachment ids.
   * @returns wire payloads in id order.
   */
  async serializeDraftAttachments(
    attachmentIds: readonly DraftAttachmentId[],
  ): Promise<DraftAttachmentSerializationResult> {
    const attachments = this.resolveDraftAttachments(attachmentIds)
    if (attachments.length !== attachmentIds.length) {
      throw new Error('conversation.serializeDraftAttachments: one or more draft attachments are no longer available')
    }
    const uploads = this.fileUploads.getSnapshot()
    return {
      attachments: await Promise.all(attachments.map(async (attachment) => {
        if (attachment.kind === 'image') return { type: 'image' as const, ...await this.encodeImage(attachment.file) }
        const upload = uploads[attachment.id]
        if (upload === undefined || upload.status !== 'ready') {
          throw new Error('conversation.serializeDraftAttachments: one or more files have not finished uploading')
        }
        return { type: 'file' as const, receiptId: upload.receiptId }
      })),
    }
  }

  /**
   * Release one browser-owned draft attachment, aborting its active upload.
   * @param id - draft attachment id.
   */
  releaseDraftAttachment(id: DraftAttachmentId): void {
    const attachment = this.draftAttachments.get(id)
    if (attachment === undefined) return
    const operation = this.fileUploadOperations.get(id)
    this.fileUploadOperations.delete(id)
    operation?.controller.abort()
    this.draftAttachments.delete(id)
    if (attachment.kind === 'image') {
      revokePreview(attachment.previewUrl)
      return
    }
    // The stored Host object stays durable; only the draft's upload state ends.
    this.fileUploads.set(Object.fromEntries(
      Object.entries(this.fileUploads.getSnapshot()).filter(([key]) => key !== id),
    ))
  }

  /**
   * Release a set of browser-owned draft attachments.
   * @param attachments - descriptors to release.
   */
  releaseDraftAttachments(attachments: readonly ComposerAttachment[]): void {
    for (const attachment of attachments) this.releaseDraftAttachment(attachment.id)
  }

  /** Apply one operation to a pending queue occurrence. */
  async updateQueue(itemId: QueueItemId, action: QueueAction): Promise<void> {
    const session = this.scopedSession('updateQueue')
    const result = await session.updateQueue(itemId, action)
    if (!result.ok) {
      if (
        action.kind === 'steer'
        && (result.error.code === 'session/steer-unavailable' || result.error.code === 'session/queue-item-not-found')
      ) return
      throw new Error(`conversation.updateQueue failed: ${result.error.code}: ${result.error.message}`)
    }
  }

  /** Cancel the scoped session's in-flight turn while preserving Queue (failures land in promptError and reject, as in send). */
  async cancel(): Promise<void> {
    const session = this.scopedSession('cancel')
    const result = await session.cancel()
    if (!result.ok) throw new Error(`conversation.cancel failed: ${result.error.code}: ${result.error.message}`)
  }

  /** Pull one older history page for the scoped Session. */
  async loadOlder(): Promise<void> {
    await this.scopedSession('loadOlder').loadOlder()
  }

  /** Resolve the caller scope's session face or throw on root contexts. */
  private scopedSession(op: string): SessionFace {
    const id = this.scopeId(op)
    const binding = this.requireSessions().binding(id)
    if (binding === undefined) throw new Error(`conversation.${op}: session "${id}" resolved no binding`)
    return binding.session
  }

  /** Read the caller's session scope tag via the sessions service; root contexts fail loud. */
  private scopeId(op: string): SessionId {
    const id = this.requireSessions().scopeOf(this.ctx)
    if (id === undefined) {
      throw new Error(`conversation.${op} requires a session scope — address one via ctx.sessions.scope(id).conversation`)
    }
    return id
  }

  private requireSessions(): ISessions {
    // Strict ctx.get, not the injection proxy: the scope-addressed pattern
    // reads the service off whatever context the tracker rebound.
    const sessions = this.ctx.get('sessions')
    if (sessions === undefined) throw new Error('conversation: sessions service unavailable')
    return sessions
  }

  /**
   * Settle one submission's draft attachments when its echo retires. Observed:
   * each image leaves the registry, handing its preview URL to the durable
   * image cache (seeded under the admitted reference so the transcript node
   * renders immediately while the cache reads canonical bytes) or revoking it
   * when the cache already holds that reference. Failed: nothing changes;
   * the ids stay registered for the composer's rail restore.
   */
  private settleSubmittedAttachments(
    sessionId: SessionId,
    attachments: readonly ComposerAttachment[],
    retirement: PendingSubmissionRetirement,
  ): void {
    if (retirement.reason !== 'observed') return
    const uiConversation = this.ctx.get('uiConversation')
    let observedIndex = 0
    for (const attachment of attachments) {
      const live = this.draftAttachments.get(attachment.id)
      const ref = retirement.attachments[observedIndex++]
      if (live === undefined) continue
      if (attachment.kind === 'file') {
        this.releaseDraftAttachment(attachment.id)
        continue
      }
      this.draftAttachments.delete(attachment.id)
      if (ref !== undefined && 'mediaType' in ref
        && uiConversation?.seedImageUrl(sessionId, ref, attachment.previewUrl) === true) continue
      revokePreview(attachment.previewUrl)
    }
  }

  /** Canonical base64 wire form of one browser image file. */
  private async encodeImage(file: File): Promise<Omit<Extract<SubmitAttachment, { type: 'image' }>, 'type'>> {
    return {
      mediaType: imageMediaType(file.type),
      data: await base64ImageOf(file),
      ...(file.name === '' ? {} : { name: file.name }),
    }
  }
}

function imageMediaType(value: string): ImageMediaType {
  switch (value) {
    case 'image/png':
    case 'image/jpeg':
    case 'image/webp':
    case 'image/gif':
      return value
    default:
      throw new UnsupportedImageMediaTypeError(value)
  }
}

/** Whether a browser-declared MIME selects the image draft path (all other files upload verbatim). */
function isImageMediaType(value: string): boolean {
  return value === 'image/png' || value === 'image/jpeg' || value === 'image/webp' || value === 'image/gif'
}

function revokePreview(url: string): void {
  if (url.startsWith('blob:')) URL.revokeObjectURL(url)
}
