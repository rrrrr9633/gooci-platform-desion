<template>
  <div class="org-page tools">
    <div class="org-crumb">APP账号授权</div>
    <el-tabs v-model="tab" @tab-change="reset">
      <el-tab-pane label="通用工具" name="general" />
      <el-tab-pane label="账号授权" name="accounts" />
    </el-tabs>
    <p v-if="error" role="alert">{{ error }} <el-button @click="load" :disabled="busy">重新加载</el-button></p>
    <el-skeleton v-else-if="!ready" :rows="4" animated />
    <template v-else>
      <div class="filters">
        <el-select v-model="source" aria-label="工具来源" placeholder="全部来源" clearable style="width: 155px">
          <el-option v-for="s in sources" :key="s" :value="s" :label="s" />
        </el-select>
        <el-input v-model="keyword" placeholder="搜索工具名称或编码" clearable aria-label="工具名称或编码" style="width: 220px" />
        <el-select v-if="accountsTab" v-model="users" multiple filterable clearable collapse-tags collapse-tags-tooltip
                   aria-label="选择账号" placeholder="选择一个或多个账号" class="accounts" :multiple-limit="500">
          <el-option v-for="u in data.accounts" :key="u.userId" :value="u.userId" :label="`${u.displayName} · ${u.userId}`" />
        </el-select>
      </div>
      <p>{{ accountsTab ? '通用工具全员可用，无需单独授权。撤销会清除此工具的功能角色和数据角色。' : '加入后本企业全员可用；移出后仅管理员和已授权账号可用。' }}</p>
      <div class="actions">
        <span aria-live="polite">已选 {{ picked.length }} 个工具{{ accountsTab ? `、${users.length} 个账号` : '' }}</span>
        <el-button type="primary" :disabled="!add.length || blocked" @click="apply(true)">{{ accountsTab ? '批量授予' : '加入通用' }}</el-button>
        <el-button :disabled="!remove.length || blocked" @click="apply(false)">{{ accountsTab ? '批量撤销' : '移出通用' }}</el-button>
      </div>
      <el-table ref="table" stripe class="org-staff-table" :data="rows" row-key="id" max-height="430" empty-text="没有符合条件的工具" @selection-change="picked = $event">
        <el-table-column type="selection" width="48" :selectable="row => !accountsTab || !row.general" />
        <el-table-column label="工具名称" prop="appName" min-width="150" />
        <el-table-column label="来源" prop="source" width="112" />
        <el-table-column label="使用范围" min-width="155">
          <template #default="{ row }">
            <el-tag v-if="row.general" type="success">通用 · 全员可用</el-tag>
            <span v-else>{{ grants.get(row.appCode)?.size || 0 }} 个授权账号</span>
            <span v-if="!row.online"> · 已下架</span>
          </template>
        </el-table-column>
        <el-table-column v-if="accountsTab" label="所选账号已授权" min-width="140">
          <template #default="{ row }">{{ row.general ? '全员' : users.length ? `${users.filter(id => grants.get(row.appCode)?.has(id)).length} / ${users.length}` : '请选择账号' }}</template>
        </el-table-column>
      </el-table>
      <AppAuthPage v-if="accountsTab" :key="revision" @saved="load" />
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../../api/http'
import { AI_CODES } from '../../api/moduleLaunch'
import { catalog, filterCatalog } from './toolModel.mjs'
import AppAuthPage from './AppAuthPage.vue'

const route = useRoute()
const tab = ref(route.query.appCode ? 'accounts' : 'general')
const accountsTab = computed(() => tab.value === 'accounts')
const source = ref(''), keyword = ref(String(route.query.appCode || ''))
const table = ref(), data = ref(), ready = ref(false), error = ref(''), busy = ref(false), revision = ref(0)
const users = ref([]), picked = ref([])
const sources = computed(() => [...new Set(data.value.tools.map(t => t.source))])
const rows = computed(() => filterCatalog(data.value.tools, source.value, keyword.value))
const grants = computed(() => {
  const map = new Map()
  for (const { appCode, userId } of data.value.grants) {
    if (!map.has(appCode)) map.set(appCode, new Set())
    map.get(appCode).add(userId)
  }
  return map
})
const blocked = computed(() => busy.value || (accountsTab.value && !users.value.length))
const add = computed(() => picked.value.filter(t => !t.general))
const remove = computed(() => picked.value.filter(t => accountsTab.value ? !t.general : t.general))
function reset() { table.value?.clearSelection(); picked.value = [] }
watch([source, keyword], reset)
async function load() {
  ready.value = false
  error.value = ''
  reset()
  try {
    const [result, board] = await Promise.all([http.get('/console/tools/manage'), http.get('/console/biz/apps')])
    data.value = { ...result, tools: catalog(result.tools, board.apps, AI_CODES) }
    users.value = users.value.filter(id => result.accounts.some(a => a.userId === id))
    revision.value++
    ready.value = true
  } catch { error.value = '无法读取授权数据。请检查登录及管理权限。' }
}
async function apply(positive) {
  if (blocked.value) return
  const action = accountsTab.value ? (positive ? 'GRANT' : 'REVOKE') : (positive ? 'GENERAL' : 'RESTRICT')
  const tools = [...(positive ? add : remove).value]
  if (!tools.length || tools.length > 200) return ElMessage.warning('每次请选择 1 至 200 个工具')
  const userIds = accountsTab.value ? [...users.value] : []
  const label = { GENERAL:'加入通用', RESTRICT:'移出通用', GRANT:'授予权限', REVOKE:'撤销权限并清除对应角色' }[action]
  busy.value = true
  try {
    const scope = userIds.length ? `${userIds.length} 个账号` : '本企业全员'
    await ElMessageBox.confirm(`${scope}，${tools.length} 个工具：${tools.map(t => t.appName).join('、')}`, label, { confirmButtonText: '确认', cancelButtonText: '取消' })
    await http.post('/console/tools/batch', { action, appCodes: tools.map(t => t.appCode), userIds })
    ElMessage.success('使用范围已更新')
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = '操作未确认，请刷新核对授权结果。'
  } finally { busy.value = false }
}
onMounted(load)
</script>

<style scoped>
.filters,.actions { display:flex; align-items:center; gap:12px; flex-wrap:wrap; margin:12px 0 }
.accounts { flex:1; min-width:min(230px,100%) }
.actions span { margin-right:auto }
.actions .el-button { margin:0 }
.org-page.tools {
  --el-font-size-base: 13px;
  font-family: inherit;
  font-size: var(--el-font-size-base);
  line-height: 1.6;
  min-width: 0;
  overflow-y: auto;
}
.tools :deep(input), .tools :deep(button) { font-family: inherit }
.tools :deep(.el-tabs__item), .tools :deep(.el-button), .tools :deep(.el-table) { font-size: var(--el-font-size-base) }
.tools > .org-staff-table { flex: none; width: 100% }
p { margin: 8px 0; color: #526578; line-height: 1.6 }
.tools > :deep(.org-page) {
  position: static;
  flex: none;
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  height: auto;
  min-height: 0;
  margin: 24px 0 0;
  padding: 0 0 16px;
  overflow: visible;
}
.tools > :deep(.org-page > .org-crumb) { position: static; margin: 0 0 8px; line-height: 22px; height: auto }
</style>
