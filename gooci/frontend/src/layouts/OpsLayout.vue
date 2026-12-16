<template>
  <div class="ops-shell">
    <header class="ops-top">
      <router-link to="/ops/home" class="ops-brand"><BrandLogo light /><span>厂商运营台</span></router-link>
      <div class="ops-right">
        <span>{{ displayName }}</span>
        <el-button link type="info" @click="onLogout">退出</el-button>
      </div>
    </header>
    <div class="ops-body">
      <nav class="ops-nav" aria-label="运营导航">
        <div v-for="[group, ...items] in sections" :key="group">
          <div class="group-title">{{ group }}</div>
          <router-link v-for="[path, label] in items" :key="path" :to="`/ops/${path}`" class="ops-link"
            :class="{ 'router-link-active': active === path }">{{ label }}</router-link>
        </div>
      </nav>
      <main class="ops-main">
        <template v-if="active === 'other'">
          <h2>其他</h2>
          <nav class="other-tabs" aria-label="其他功能">
            <router-link v-for="[key, label] in tabs" :key="key" :to="`/ops/${key}`">{{ label }}</router-link>
          </nav>
        </template>
        <router-link v-if="route.name === 'opsEnter'" class="back" :to="route.query.from === 'home' ? '/ops/home' : '/ops/tenants'">← 返回{{ route.query.from === 'home' ? '运营首页' : '租户列表' }}</router-link>
        <router-view />
      </main>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import BrandLogo from '../components/BrandLogo.vue'
import opsHttp from '../api/opsHttp'
import { sections, tabs } from '../views/ops/navigation'

const route = useRoute()
const router = useRouter()
const displayName = ref('厂商运营')
const active = computed(() => {
  const path = route.path.split('/')[2]
  if (tabs.some(([key]) => key === path)) return 'other'
  return path === 'enter' ? 'tenants' : path
})

onMounted(async () => {
  try {
    const data = await opsHttp.get('/session')
    displayName.value = data.displayName || '厂商运营'
  } catch {
    /* 拦截器会跳登录 */
  }
})

function onLogout() {
  localStorage.removeItem('gooci-ops-token')
  router.push('/ops/login')
}
</script>

<style scoped>
.ops-nav { overflow: auto; flex-shrink: 0; }
.group-title { color: var(--gooci-muted); font-size: 12px; padding: 12px 12px 6px; }
.ops-link { font-size: 14px; white-space: nowrap; }
.ops-link.router-link-active { font-weight: 600; }
.ops-main { min-width: 0; }
h2 { margin: 0 0 12px; font-size: 20px; }
.other-tabs { display: flex; gap: 24px; border-bottom: 1px solid var(--gooci-line); margin-bottom: 18px; }
.other-tabs a, .back { display: inline-block; padding: 10px 0; color: var(--gooci-text); font-size: 14px; }
.other-tabs .router-link-active, .back { color: var(--gooci-primary-dark); }
.other-tabs .router-link-active { border-bottom: 2px solid currentColor; }
@media(max-width: 760px) {
  .ops-body { flex-direction: column; }
  .ops-nav { display: flex; width: auto; padding: 6px; }
  .ops-nav > div { display: flex; }
  .group-title { display: none; }
  .ops-main { padding: 14px; }
  .ops-brand span { display: none; }
}
</style>
