import type { IWorkspaces, WorkspaceSnapshot, WorkspaceView } from '@deepseek-ai/dsh-api-workspace-controller/client'

type Mode = 'pending' | 'standalone' | 'managed' | 'denied'
const projectId = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/iu

/** Display-only project bindings. A name, app code or bare directory ID is not a binding. */
function projectNames(data: unknown): Map<string, string> {
  const result = new Map<string, string>()
  if (!data || typeof data !== 'object' || !('plants' in data) || !Array.isArray(data.plants)) return result
  for (const plant of data.plants) {
    if (typeof plant?.id !== 'string' || !projectId.test(plant.id)
      || plant.sandboxRel !== `.gooci-plants/${plant.id}` || typeof plant.appName !== 'string') continue
    const name = plant.appName.trim()
    if (!name || name.includes(plant.id)) continue
    result.set(plant.sandboxRel, result.has(plant.sandboxRel) ? '' : name)
  }
  return result
}

/** Per-client, memory-only workspace grants. Never relabel or reassign persisted sessions. */
export class WorkspaceAccess {
  mode: Mode = 'pending'
  private readonly listeners = new Set<() => void>()
  private readonly personal = new Map<string, string>()
  private projects = new Map<string, string>()
  private previous?: WorkspaceSnapshot
  private projection: WorkspaceSnapshot | undefined
  private pending: AbortController | undefined
  private readonly adopting = new Map<string, Promise<WorkspaceView>>()

  constructor(private readonly source: IWorkspaces) {}

  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    const unsubscribe = this.source.list.subscribe(listener)
    return () => { this.listeners.delete(listener); unsubscribe() }
  }

  private changed() {
    this.projection = undefined
    for (const listener of this.listeners) listener()
  }

  /** Layout publishes only resolved catalog modes. A pending catalog cannot start a recent session. */
  watch() {
    const update = () => {
      const mode = document.getElementById('workbench-main')?.getAttribute('data-workspace-mode')
      if ((mode !== 'standalone' && mode !== 'managed' && mode !== 'denied') || this.mode === mode) return
      this.mode = mode
      this.pending?.abort()
      this.personal.clear()
      this.projects.clear()
      this.adopting.clear()
      this.changed()
      if (mode === 'managed') void this.refresh()
    }
    const reload = () => { if (this.mode === 'managed') void this.refresh() }
    document.addEventListener('gooci:workspace-mode', update)
    window.addEventListener('gooci:plants-changed', reload)
    update()
    return () => {
      document.removeEventListener('gooci:workspace-mode', update)
      window.removeEventListener('gooci:plants-changed', reload)
      this.pending?.abort()
      this.adopting.clear()
    }
  }

  private async refresh() {
    this.pending?.abort()
    const controller = this.pending = new AbortController()
    try {
      const result = await fetch('/gooci/plants', {
        credentials: 'same-origin', cache: 'no-store', redirect: 'error',
        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(15000)]),
      })
      const names = projectNames(result.ok ? await result.json() : undefined)
      if (!controller.signal.aborted) this.projects = names
    } catch {
      if (!controller.signal.aborted) this.projects.clear()
    }
    if (!controller.signal.aborted) this.changed()
  }

  private project(path: string) {
    const relative = path.replaceAll('\\', '/').match(/\/(\.gooci-plants\/[^/]+)$/u)?.[1]
    return relative && this.projects.get(relative)
  }

  allows(workspace: WorkspaceView) {
    return this.mode === 'standalone' || (this.mode === 'managed'
      && (this.personal.has(workspace.path) || !!this.project(workspace.path)))
  }

  /** A personal path comes only from a successful picker response. */
  readonly adopt = (input: { path: string }): Promise<WorkspaceView> => {
    if (this.mode === 'standalone') return this.source.create(input)
    if (this.mode !== 'managed') return Promise.reject(new Error('请重新打开工作台。'))
    const { path } = input
    const existing = this.adopting.get(path)
    if (existing) return existing
    const known = this.source.list.getSnapshot().items.find(item => item.path === path)
    const task = (known ? Promise.resolve(known) : this.source.create(input)).then(item => {
      if (item.path !== path || this.adopting.get(path) !== task) throw new Error('请重新选择工作区。')
      const child = path.replaceAll('\\', '/').split('/.gooci-employees/')[1]?.split('/').slice(2).at(-1)
      this.personal.set(path, child && !projectId.test(child) ? child : '个人工作区')
      this.changed()
      return item
    }).finally(() => { if (this.adopting.get(path) === task) this.adopting.delete(path) })
    this.adopting.set(path, task)
    return task
  }

  /** UI snapshots do not expose host paths in hover cards, copy actions or search. */
  readonly getSnapshot = (): WorkspaceSnapshot => {
    const state = this.source.list.getSnapshot()
    if (this.mode === 'standalone') return state
    if (state === this.previous && this.projection) return this.projection
    this.previous = state
    this.projection = { ...state, items: state.items.map(item => {
      const path = item.path.replaceAll('\\', '/')
      const title = this.personal.get(item.path) ?? (path.includes('/.gooci-plants/')
        ? this.project(path) || '项目工作区'
        : path.includes('/.gooci-employees/') ? '个人工作区' : '工作区')
      return { ...item, title, path: '' }
    }) }
    return this.projection
  }
}
