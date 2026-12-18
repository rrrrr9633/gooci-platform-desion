<template>
  <div class="shell">
    <header class="top">
      <div class="brand">
        <span class="mark">延</span>
        <span class="name">延伟电力</span>
      </div>
      <div v-if="actorReady" class="who">{{ identity.name }}{{ identity.title ? ' · ' + identity.title : '' }}</div>
    </header>

    <aside class="rail">
      <nav>
        <section v-for="group in groups" :key="group.code" class="g">
          <h2>{{ group.name }}</h2>
          <router-link
            v-for="item in group.items"
            :key="item.code"
            :to="item.path"
            class="item"
            :class="{ on: current === item.code }"
          >
            <NavIcon :code="item.code" />
            <span>{{ item.name }}</span>
          </router-link>
        </section>
      </nav>
    </aside>

    <main class="stage">
      <section v-if="status !== 'ready'" class="page nav-status" role="status" aria-live="polite">
        <p v-if="status === 'loading'">正在加载菜单…</p>
        <template v-else-if="status === 'empty'">
          <h1>已进入延伟电力，但当前账号暂无可用菜单</h1>
          <p>请联系管理员在「身份权限」中为当前账号分配角色，然后重新加载菜单。</p>
          <button type="button" @click="reload">重新加载</button>
        </template>
        <template v-else>
          <h1>{{ actorReady ? '菜单加载失败' : '账号信息加载失败' }}</h1>
          <p>请检查网络连接后重试。如果仍然无法加载，请联系管理员。</p>
          <button type="button" @click="reload">重试</button>
        </template>
      </section>
      <template v-else>
        <div class="work-tabs">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            type="button"
            class="work-tab"
            :class="{ on: tab.key === activeKey }"
            @click="router.push(tab.path)"
          >
            <span>{{ tab.title }}</span>
            <i v-if="tabs.length > 1" class="x" @click.stop="close(tab.key)">×</i>
          </button>
        </div>
        <div class="work-stack">
          <div
            v-for="tab in tabs"
            :key="tab.key"
            class="work-layer"
            :class="{ show: tab.key === activeKey }"
          >
            <component :is="paneOf(tab.path)" />
          </div>
        </div>
      </template>
    </main>
  </div>
</template>

<script setup>
import { computed, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import http from '../api/http'
import { identity, loadActor } from '../shell/identity'
import NavIcon from '../components/NavIcon.vue'
import { cacheKey } from '../shell/workspace'
import { useNavigation } from '../shell/navigation'

const route = useRoute()
const router = useRouter()
const { tree, groups, tabs, close, status, actorReady, reload } = useNavigation(
  route, router, loadActor,
  entry => http.get('/nav', { params: entry ? { entry } : {} }),
  import.meta.env.VITE_ENTRY
)
provide('navTree', tree)
const activeKey = computed(() => cacheKey(route))
const current = computed(() => {
  const path = route.path
  for (const group of groups.value) {
    for (const item of group.items) {
      if (item.path === path || path.startsWith(item.path + '/')) return item.code
    }
  }
  return ''
})

function paneOf(path) {
  return router.resolve(path).matched.at(-1)?.components?.default
}
</script>

<style scoped>
.nav-status {
  align-items: flex-start;
  overflow: auto;
  gap: 12px;
  font-size: 14px;
  line-height: 1.6;
  color: #5c5a55;
}
.nav-status button {
  margin-top: 6px;
  padding: 6px 16px;
  background: var(--ink);
  color: var(--on);
  border: 0;
  border-radius: 2px;
  font: inherit;
  cursor: pointer;
}
.nav-status button:hover { background: #393a40; }
.nav-status button:focus-visible { outline: 2px solid var(--ink); outline-offset: 3px; }
.nav-status button:active { background: var(--top); }
</style>
