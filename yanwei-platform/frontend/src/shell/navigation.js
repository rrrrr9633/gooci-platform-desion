import { computed, onScopeDispose, ref, watch } from 'vue'
import { useWorkspace } from './workspace.js'

function supported(route) {
  return route.name && route.name !== 'home' && route.name !== 'module' &&
    route.matched.length > 1 && route.matched.at(-1).components?.default
}

function visibleMenu(data, router) {
  if (!Array.isArray(data?.groups)) throw new Error('菜单格式错误')
  const groups = []
  for (const group of data.groups) {
    const items = group.items.filter(item =>
      typeof item?.code === 'string' && item.code && typeof item.name === 'string' && item.name &&
      typeof item.path === 'string' && /^\/(?!\/)[^?#]+$/.test(item.path) &&
      supported(router.resolve(item.path))
    )
    if (items.length) groups.push({ ...group, items })
  }
  if (!groups.length && data.groups.some(group => group.items.length)) {
    throw new Error('当前版本不支持返回的菜单')
  }
  return { groups, landingCode: data.landingCode }
}

function allows(item, route) {
  if (item.path === route.path) return true
  // 详情页不单列菜单，只继承所属列表的访问范围。
  return (route.name === 'order-detail' && item.path === '/orders') ||
    (route.name === 'qc-fill' && item.path === '/inspection')
}

export function useNavigation(route, router, loadActor, fetchMenu, defaultEntry = '') {
  const tree = ref(null)
  const groups = computed(() => tree.value?.groups || [])
  const { tabs, open, close } = useWorkspace(route, router, groups)
  const status = ref('loading')
  const actorReady = ref(false)
  let entry
  let version = 0
  onScopeDispose(() => { version++ })

  function clear(next) {
    tree.value = null
    tabs.value = []
    status.value = next
  }

  async function reload() {
    const request = ++version
    const current = () => request === version
    clear('loading')
    actorReady.value = false
    try {
      await loadActor(current)
      if (!current()) return
      actorReady.value = true
      const data = await fetchMenu(entry)
      if (!current()) return
      const menu = visibleMenu(data, router)
      if (!menu.groups.length) return clear('empty')
      tree.value = menu
    } catch {
      if (current()) clear('error')
    }
  }

  // 换到落地页或点击普通链接会去掉 entry；沿用本次入口，不重新请求默认菜单。
  watch(() => route.query.entry, hint => {
    const next = typeof hint === 'string' && hint ? hint : (entry ?? defaultEntry)
    if (entry === next) return
    entry = next
    reload()
  }, { immediate: true })

  // 首次深链和重试成功时 path 不一定变化，必须同时等待菜单。
  watch([tree, () => route.path], async ([menu], _, onCleanup) => {
    if (!menu) return
    const items = menu.groups.flatMap(group => group.items)
    if (supported(route) && items.some(item => allows(item, route))) {
      open(route)
      status.value = 'ready'
      return
    }
    status.value = 'loading'
    const landing = items.find(item => item.code === menu.landingCode) || items[0]
    let cancelled = false
    onCleanup(() => { cancelled = true })
    try {
      const failure = await router.replace(landing.path)
      if (failure && !cancelled && tree.value === menu) clear('error')
    } catch {
      if (!cancelled && tree.value === menu) clear('error')
    }
  })

  return { tree, groups, tabs, close, status, actorReady, reload }
}
