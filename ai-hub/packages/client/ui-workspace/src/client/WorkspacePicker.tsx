/**
 * Workspace pick/add flow. WorkspacePickFlow is the reusable core (menu +
 * path error dialog) consumed directly by WorkspaceBrowser (same package) and
 * wrapped by WorkspacePicker for the conversation empty-state slot
 * registration. Directory picking itself lives in the composed flow package's
 * slot occupant (see the contract module doc): this core only opens the flow,
 * adopts the picked path, and owns the error surface. Adding a workspace has
 * exactly one route — pick a host directory, new or existing — because the
 * occupant's own create-folder affordance already covers creating one.
 */
import type { ReactNode, RefObject } from 'react'
import { useCallback, useEffect, useState } from 'react'
import {
  Button, IconFolderClose16, IconPlusOutline16, Menu, Modal, type MenuEntry,
} from '@deepseek-ai/dsh-client-ui-primitives'
import type {
  WorkspaceId, WorkspaceSnapshot, WorkspaceView,
} from '@deepseek-ai/dsh-api-workspace-controller/client'
import type { SnapshotSelectorHook } from '@deepseek-ai/dsh-client-ui-slots'
import type { DirectoryFlowOwnerProps, WorkspacePickerProps } from './contract/slots.ts'
import css from './WorkspacePicker.module.css'

const ADD_WORKSPACE = '::add-workspace'

/** Core flow props: the owner supplies popover control and pick semantics. */
export interface WorkspacePickFlowProps {
  /** The standard locale seat, forwarded by whichever slot entry hosts the flow. */
  t: WorkspacePickerProps['t']
  /** Popover visibility (anchor button toggle state, owner-local). */
  open: boolean
  /** The anchor button element — the popover's placement anchor. */
  anchorRef?: RefObject<HTMLElement | null> | undefined
  /** Selector hook over the workspace list (framework standard hook). */
  useWorkspaces: <S>(selector: (state: WorkspaceSnapshot) => S) => S
  /** Adopt a picked host directory as a real Workspace. */
  createWorkspace: (input: { path: string }) => Promise<WorkspaceView>
  /** Bound occupancy selector hook for this surface's directory-flow hole (empty leaves the surface with no add action). */
  useDirectoryFlow: SnapshotSelectorHook<boolean>
  /** Render this surface's directory-flow hole with the owner conversation (the entry's narrowed renderSlot). */
  renderDirectoryFlow: (owner: DirectoryFlowOwnerProps) => ReactNode
  /** A real Workspace was picked or created. */
  onPick: (workspaceId: WorkspaceId) => void
  /** Close the popover (outside click / Escape / post-pick). */
  onClose: () => void
  /** Only offer the add action, hide existing workspaces. */
  addOnly?: boolean
  /** Menu opening direction relative to the anchor. */
  side?: 'bottom' | 'top' | 'right'
  /** Currently active workspace (trailing check in the picker list). */
  selectedId?: WorkspaceId | undefined
}

/**
 * Render the pick menu plus the adoption error dialog.
 * @param props - owner-controlled flow props.
 * @returns menu + dialog elements.
 */
export function WorkspacePickFlow(props: WorkspacePickFlowProps) {
  const [managed, setManaged] = useState<boolean | null>(null)
  const [requested, setRequested] = useState(false)
  useEffect(() => {
    const frame = document.getElementById('workbench-main')
    const update = () => {
      const mode = frame?.getAttribute('data-workspace-mode')
      setManaged(!frame || mode === 'standalone' ? false
        : mode === 'denied' || frame.hasAttribute('data-gooci-development') ? true : null)
    }
    update()
    if (!frame) return
    const observer = new MutationObserver(update)
    observer.observe(frame, { attributes: true, attributeFilter: ['data-gooci-development', 'data-workspace-mode'] })
    const select = () => { if (props.addOnly) setRequested(true) }
    window.addEventListener('gooci:choose-workspace', select)
    return () => {
      observer.disconnect()
      window.removeEventListener('gooci:choose-workspace', select)
    }
  }, [props.addOnly])
  if (managed === null) return null
  if (!managed) return <HostPicker {...props} />
  return <PersonalPicker {...props} open={props.open || requested}
    onClose={() => { setRequested(false); props.onClose() }}
    onPick={id => { setRequested(false); props.onPick(id) }} />
}

type Listing = { parts: string[], children: string[], path: string }
type Result = { status: number, data?: Listing }
type Interaction = { attempted: boolean, generation: number, root?: Promise<Result> }
const interactions = new WeakMap<Element, Interaction>()

function interactionFor(frame: Element) {
  let interaction = interactions.get(frame)
  if (!interaction) {
    interaction = { attempted: false, generation: 0 }
    interactions.set(frame, interaction)
  }
  return interaction
}

async function directory(parts: string[], name?: string): Promise<Result> {
  const response = await fetch('/gooci/plants/workspaces', {
    method: 'POST', credentials: 'same-origin', redirect: 'error',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ parts, name }),
    signal: AbortSignal.timeout(15000),
  })
  if (!response.ok) return { status: response.status }
  const data: Listing = await response.json()
  if (!Array.isArray(data.parts) || !Array.isArray(data.children) || typeof data.path !== 'string' || !data.path
    || !data.children.every(item => typeof item === 'string')
    || JSON.stringify(data.parts) !== JSON.stringify(name ? [...parts, name] : parts)) throw new Error()
  return { status: response.status, data }
}

/** Only the authenticated server resolves personal directory names to host paths. */
function PersonalPicker({ open, onClose, onPick, selectedId, createWorkspace, addOnly }: WorkspacePickFlowProps) {
  const [parts, setParts] = useState<string[]>([])
  const [children, setChildren] = useState<string[]>([])
  const [name, setName] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [request] = useState(() => ({ version: 0, onPick, createWorkspace, current: undefined as Listing | undefined }))
  useEffect(() => { Object.assign(request, { onPick, createWorkspace }) }, [request, onPick, createWorkspace])
  const [frame] = useState(() => document.getElementById('workbench-main')!)
  const interaction = interactionFor(frame)
  const browse = useCallback(async (target: string[], adopt: boolean, child?: string) => {
    const version = ++request.version
    const generation = ++interaction.generation
    const current = () => version === request.version && generation === interaction.generation
    setBusy(true)
    setError('')
    try {
      const cached = adopt && !child && request.current?.parts === target ? request.current : undefined
      request.current = undefined
      const { status, data } = frame.getAttribute('data-workspace-mode') === 'denied' ? { status: 403, data: undefined }
        : cached ? { status: 200, data: cached }
          : target.length || child ? await directory(target, child)
            : await (interaction.root ??= directory([]).finally(() => { delete interaction.root }))
      if (!current()) return
      if (!data) {
        if (status === 409 && child) setError('已有同名工作区，请换一个名称。')
        else {
          setChildren([])
          setError(status === 403 || status === 401
            ? '工作区访问被拒绝。请从谷器工作台重新打开 AI 中台。'
            : status === 503 ? '个人工作区隔离环境不可用，请稍后重试或联系管理员。'
              : '工作区暂时不可用，请重新加载。')
        }
        return
      }
      request.current = data
      setParts(data.parts)
      setChildren(data.children)
      setName('')
      setCreating(false)
      if (adopt) {
        const workspace = await request.createWorkspace({ path: data.path })
        if (current() && workspace.path === data.path && workspace.workspaceId) request.onPick(workspace.workspaceId)
        else if (current()) throw new Error()
      }
    } catch {
      if (current()) setError('无法打开工作区，请检查连接后重新加载。')
    } finally {
      if (version === request.version) setBusy(false)
    }
  }, [frame, interaction, request])
  const [creating, setCreating] = useState(false)
  useEffect(() => {
    if (selectedId) interaction.attempted = true
    if (open) {
      interaction.attempted = true
      setCreating(false)
      setName('')
      setParts([])
      void browse([], false)
    } else if (!selectedId && !addOnly && !interaction.attempted) {
      const timer = setTimeout(() => {
        if (interaction.attempted) return
        interaction.attempted = true
        void browse([], true)
      }, 0)
      return () => { clearTimeout(timer); request.version++ }
    }
    return () => { request.version++ }
  }, [open, selectedId, addOnly, browse, request, interaction])
  if (!open) return !addOnly && !selectedId && error ? <span role="status">{error}</span> : null
  const duplicate = creating && error.startsWith('已有同名')
  const failed = !!error && !duplicate
  const submit = () => {
    if (!busy && !failed && (!creating || name.trim())) void browse(parts, true, creating ? name.trim() : undefined)
  }
  return <Modal open={open} onClose={onClose} closeLabel="关闭" title="选择工作区" footer={<>
    <Button variant="outline" onClick={onClose}>取消</Button>
    {failed ? <Button variant="primary" onClick={() => void browse([], false)}>重新加载</Button>
      : <Button variant="primary" disabled={busy || duplicate || (creating && !name.trim())} onClick={submit}>{creating ? '创建并进入' : '进入工作区'}</Button>}
  </>}>
    <div style={{ display: 'grid', gap: 16, paddingBlock: 8, lineHeight: 1.6 }}>
      {busy ? <div role="status">正在打开工作区…</div> : failed ? <div role="alert" style={{ padding: 16, borderRadius: 10, background: '#fff3f1', color: '#92291e' }}>{error}</div> : <>
        <nav aria-label="工作区路径" style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap', overflowWrap: 'anywhere' }}>
          <Button variant="outline" onClick={() => void browse([], false)}>我的工作区</Button>
          {parts.map((part, i) => <Button key={i} variant="outline" onClick={() => void browse(parts.slice(0, i + 1), false)}>› {part}</Button>)}
        </nav>
        {creating ? <form onSubmit={event => { event.preventDefault(); if (!duplicate) submit() }}>
          <label>工作区名称<input autoFocus placeholder="例如：生产日报" maxLength={64} value={name} aria-invalid={duplicate} style={{ display: 'block', boxSizing: 'border-box', width: '100%', padding: '10px 12px', marginBlock: 8, borderRadius: 8, border: '1px solid #879bb5', background: 'transparent', color: 'inherit', font: 'inherit' }} onChange={event => { setName(event.target.value); setError('') }} /></label>
          {duplicate && <div role="alert">{error}</div>}
          <button type="button" style={{ cursor: 'pointer', color: 'inherit', background: 'transparent', border: 0 }} onClick={() => { setCreating(false); setError('') }}>返回列表</button>
        </form> : <>
          <div style={{ maxHeight: '35vh', overflow: 'auto', display: 'grid', gap: 4 }}>
            <div aria-current="location" style={{ display: 'flex', alignItems: 'center', gap: 10, padding: 12, background: '#edf4ff', color: '#174caa', borderRadius: 8, overflowWrap: 'anywhere' }}><IconFolderClose16 size={16} />{parts.at(-1) ?? '个人工作区'}<span style={{ marginInlineStart: 'auto', whiteSpace: 'nowrap' }}>已选中</span></div>
            {children.map(child => <button type="button" key={child} style={{ display: 'flex', gap: 10, alignItems: 'center', padding: 12, cursor: 'pointer', background: 'transparent', color: 'inherit', font: 'inherit', border: 0, textAlign: 'start', overflowWrap: 'anywhere' }} onClick={() => void browse([...parts, child], false)}><IconFolderClose16 size={16} />{child}<span aria-hidden style={{ marginInlineStart: 'auto' }}>›</span></button>)}
          </div>
          <Button variant="outline" onClick={() => setCreating(true)}><IconPlusOutline16 size={16} />新建工作区</Button>
        </>}
      </>}
    </div>
  </Modal>
}

function HostPicker({
  t,
  open,
  anchorRef,
  useWorkspaces,
  createWorkspace,
  useDirectoryFlow,
  renderDirectoryFlow,
  onPick,
  onClose,
  addOnly = false,
  side = 'bottom',
  selectedId,
}: WorkspacePickFlowProps) {
  const workspaceSnapshot = useWorkspaces(state => state)
  const workspaces = workspaceSnapshot.items
  const getAnchorRect = useCallback(
    () => anchorRef?.current?.getBoundingClientRect() ?? null,
    [anchorRef],
  )
  const [errorOpen, setErrorOpen] = useState(false)
  const [modalError, setModalError] = useState<string | null>(null)
  const [flowOpen, setFlowOpen] = useState(false)
  const [pickingFolder, setPickingFolder] = useState(false)
  // One picking interaction at a time: while the flow is open (native chooser
  // pending, browse dialog up) or its pick is being adopted, every other
  // menu action stays disabled — a late outcome must not race a concurrent
  // selection or adoption.
  const flowBusy = flowOpen || pickingFolder

  // The occupied hole gates the picking affordance: with no composed flow the
  // entry simply is not there (the seam's documented no-flow default). The
  // framework-bound hook keeps occupancy live: flow plugins activate (and
  // HMR-reload) independently of this menu's renders.
  const flowAvailable = useDirectoryFlow(occupied => occupied)
  // An occupant that unloads mid-interaction leaves nobody to cancel: an
  // open flow over an empty hole withdraws so the menu actions come back.
  // flowOpen is a dependency because the flow can also OPEN over an already
  // empty hole (Choose again after the occupant unloaded with the error
  // dialog up) — that transition must snap back too, not just occupancy loss.
  useEffect(() => {
    if (flowOpen && !flowAvailable) setFlowOpen(false)
  }, [flowOpen, flowAvailable])
  const addEntries: MenuEntry[] = flowAvailable
    ? [{ id: ADD_WORKSPACE, label: t('menu.addWorkspace'), icon: <IconPlusOutline16 size={16} />, disabled: flowBusy }]
    : []
  // With workspaces listed, the add action pins below the scroll region
  // (divider + always visible); otherwise it IS the menu.
  const pinAdd = !addOnly && workspaces.length > 0
  const items: MenuEntry[] = pinAdd
    ? workspaces.map(workspace => ({
      id: workspace.workspaceId,
      label: workspace.title,
      icon: <IconFolderClose16 size={16} />,
      disabled: flowBusy,
    }))
    : addEntries
  // Nothing listed and nothing to add with (a composition that mounts this
  // package without any directory-picker): an empty popover would claim a
  // choice that does not exist, so the anchor gesture shows nothing at all.
  const menuIsEmpty = items.length === 0

  const closeModal = (): void => {
    setErrorOpen(false)
    setModalError(null)
  }

  /** Adopt a picked directory; failures land in the folder-error dialog (Choose again reopens the flow). */
  const adoptDirectory = (path: string): Promise<void> =>
    createWorkspace({ path }).then((workspace) => {
      setFlowOpen(false)
      onPick(workspace.workspaceId)
    }).catch((reason: unknown) => {
      setModalError(reason instanceof Error ? reason.message : String(reason))
      setFlowOpen(false)
      setErrorOpen(true)
    })

  const openDirectoryFlow = useCallback((): void => {
    onClose()
    setErrorOpen(false)
    setModalError(null)
    setFlowOpen(true)
  }, [onClose])

  // A menu exists to disambiguate between targets. With no workspaces listed
  // and the add action the only entry left, the anchor gesture IS that action:
  // a one-row popover would cost a click and offer nothing to choose between.
  // The owner's open request is consumed the same way selecting the entry
  // would consume it (close the popover, raise the flow). An empty list is
  // only final once the baseline lands — until then the menu stays up with its
  // loading status instead of jumping into a flow the arriving list would have
  // made unnecessary; the add-only surface lists nothing and never waits.
  const listSettled = addOnly || workspaceSnapshot.phase === 'ready'
  const addIsTheOnlyEntry = !pinAdd && listSettled && addEntries.length === 1
  // `flowBusy` gates this exactly as it disables the equivalent menu entry: a
  // pick still being adopted owns the surface until it settles.
  useEffect(() => {
    if (open && addIsTheOnlyEntry && !flowBusy) openDirectoryFlow()
  }, [open, addIsTheOnlyEntry, flowBusy, openDirectoryFlow])

  /** Owner side of the flow conversation: adopt keeps the flow open (busy) until the Host answers. */
  const flowOwner: DirectoryFlowOwnerProps = {
    open: flowOpen,
    busy: pickingFolder,
    onPicked: (path) => {
      setPickingFolder(true)
      void adoptDirectory(path).finally(() => { setPickingFolder(false) })
    },
    onCancel: () => { setFlowOpen(false) },
    onError: (message) => {
      setFlowOpen(false)
      setModalError(message)
      setErrorOpen(true)
    },
  }

  const handleSelect = (id: string): void => {
    if (id === ADD_WORKSPACE) {
      openDirectoryFlow()
      return
    }
    onPick(id as WorkspaceId)
  }

  return (
    <>
      <Menu
        open={open && !addIsTheOnlyEntry && !menuIsEmpty}
        anchor={null}
        items={items}
        {...pinAdd ? { footer: addEntries } : {}}
        selectedId={selectedId}
        onSelect={handleSelect}
        onClose={onClose}
        side={side}
        portal
        getAnchorRect={getAnchorRect}
      />
      {open && !addIsTheOnlyEntry && !menuIsEmpty && workspaceSnapshot.phase === 'pending' && <div className={css.menuStatus} role="status">{t('picker.loading')}</div>}
      {renderDirectoryFlow(flowOwner)}
      <Modal
        open={errorOpen}
        onClose={closeModal}
        closeLabel={t('close')}
        title={t('folderError.title')}
        footer={(
          <>
            <Button variant="outline" className={css.modalAction} onClick={closeModal}>{t('cancel')}</Button>
            {/* Retrying needs an occupant to serve the flow; without one the
              * button would open a flow nobody can answer or cancel. */}
            <Button variant="primary" className={css.modalAction} disabled={!flowAvailable} onClick={openDirectoryFlow}>{t('folderError.retry')}</Button>
          </>
        )}
      >
        <div className={css.modalError} role="alert">{modalError}</div>
      </Modal>
    </>
  )
}

/**
 * The conversation empty-state registration: adapts the owner share to the
 * core flow (all state and semantics live in the flow / the owner).
 * @param props - empty-state slot props (owner share + injected creation callback).
 * @returns the flow element.
 */
export function WorkspacePicker({
  open,
  anchorRef,
  useWorkspaces,
  selectedId,
  onPick,
  onClose,
  createWorkspace,
  useDirectoryFlow,
  renderSlot,
  t,
}: WorkspacePickerProps) {
  return (
    <WorkspacePickFlow
      t={t}
      open={open}
      anchorRef={anchorRef}
      useWorkspaces={useWorkspaces}
      createWorkspace={createWorkspace}
      useDirectoryFlow={useDirectoryFlow}
      renderDirectoryFlow={owner => renderSlot('conversation.hero.workspace.directoryFlow', owner)}
      selectedId={selectedId}
      onPick={onPick}
      onClose={onClose}
    />
  )
}
