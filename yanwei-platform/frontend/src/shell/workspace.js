import { ref } from 'vue'

const tabs = ref([])
const extraTitle = {}

export function cacheKey(route) {
  if (route.name && route.name !== 'module' && route.name !== 'home') return String(route.name)
  if (route.params?.code) return 'mod-' + route.params.code
  return 'p-' + String(route.path || '').replace(/[^\w-]+/g, '')
}

export function setTabTitle(key, title) {
  extraTitle[key] = title
  const tab = tabs.value.find((t) => t.key === key)
  if (tab) tab.title = title
}

export function useWorkspace(route, router, groups) {
  function titleOf(r) {
    const key = cacheKey(r)
    if (extraTitle[key]) return extraTitle[key]
    const path = r.path
    for (const group of groups.value || []) {
      const hit = (group.items || []).find((item) => item.path === path)
      if (hit) return hit.name
    }
    if (r.name === 'order-detail') return '订单详情'
    if (r.name === 'qc-fill') return '检验单填报'
    return path
  }

  function open(r) {
    if (!r.path || r.path === '/') return
    const key = cacheKey(r)
    const hit = tabs.value.find((tab) => tab.key === key)
    if (hit) {
      hit.path = r.path
      if (extraTitle[key]) hit.title = extraTitle[key]
      return
    }
    tabs.value.push({ key, path: r.path, title: titleOf(r) })
  }

  function close(key) {
    const i = tabs.value.findIndex((tab) => tab.key === key)
    if (i < 0 || tabs.value.length === 1) return
    const cur = tabs.value[i]
    tabs.value.splice(i, 1)
    if (route.path === cur.path) {
      const next = tabs.value[Math.min(i, tabs.value.length - 1)]
      router.push(next.path)
    }
  }

  return { tabs, open, close, cacheKey }
}
