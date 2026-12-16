<template>
  <div class="org-page">
    <div class="org-inbox-title">定制需求历史</div>
    <p class="org-inbox-hint">这里记录本企业已提出的需求和处理进度。新需求请到 AI 中台整理或直接填写。</p>
    <div class="org-inbox-tools">
      <div></div>
      <a class="org-gold" :href="hub" target="_blank" rel="noopener noreferrer" @click="refreshOnReturn = true">去 AI 中台提出需求</a>
    </div>
    <p v-if="failed" role="alert">暂时无法读取历史。<button type="button" @click="load">重新加载</button></p>
    <el-table v-else v-loading="loading" class="org-staff-table" :data="rows" stripe empty-text="本企业还没提过定制需求">
      <el-table-column prop="reqNo" label="需求号" width="140" />
      <el-table-column prop="content" label="需求内容" min-width="280" />
      <el-table-column prop="askedDate" label="提出时间" width="120" />
      <el-table-column prop="askCount" label="需求数" width="90" />
      <el-table-column label="状态" width="140">
        <template #default="{ row }">
          <span class="tag" :class="tone(row.statusFlag)">{{ row.statusText }}</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import http from '../../api/http'

const hub = useRouter().resolve('/workbench/ext/AI_HUB?fn=AI_HUB').href
const rows = ref([])
const failed = ref(false)
const loading = ref(false)
const refreshOnReturn = ref(false)

function tone(flag) {
  if (flag === 'wait') return 'warn'
  if (flag === 'backflow') return 'info'
  if (flag === 'absorbed') return 'ok'
  return 'plain'
}

async function load() {
  if (loading.value) return
  loading.value = true
  failed.value = false
  try {
    rows.value = await http.get('/console/custom-requests')
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}

function refresh() {
  if (refreshOnReturn.value) {
    refreshOnReturn.value = false
    load()
  }
}

onMounted(() => {
  load()
  window.addEventListener('focus', refresh)
})
onUnmounted(() => window.removeEventListener('focus', refresh))
</script>

<style scoped>
a.org-gold { text-decoration: none; display: inline-flex; align-items: center; }
.tag {
  display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 4px;
  font-size: 10.5px; font-weight: 600; white-space: nowrap; border: 1px solid transparent;
}
.tag.ok { color: #15803d; background: #eefaf1; border-color: #bfe6cb; }
.tag.info { color: #1d4ed8; background: #eff5ff; border-color: #c7d9fb; }
.tag.warn { color: #b45309; background: #fff7ed; border-color: #fed7aa; }
.tag.plain { color: #6b7280; background: #f6f8fb; border-color: #e2e8f0; }
</style>
