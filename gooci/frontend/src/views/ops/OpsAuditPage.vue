<template>
  <div class="ops-page">
    <header class="pagehead">
      <div>
        <h2>审计日志</h2>
        <p>列表和导出不含已识别的历史样例。全链校验包含历史样例，不受时间范围限制。</p>
      </div>
      <div class="actions">
        <el-button size="small" :disabled="busy || !rows.length" :loading="exporting" @click="onExport">
          按条件导出 CSV
        </el-button>
        <el-button size="small" type="primary" :disabled="busy" :loading="verifying" @click="onVerify">
          校验全链
        </el-button>
      </div>
    </header>

    <el-alert v-if="verify" :type="verify.ok ? 'success' : 'warning'" show-icon
      :title="verify.message" :closable="true" @close="verify = null" />
    <section class="card" aria-label="运营操作记录" :aria-busy="loading">
      <div class="filters">
        <label for="audit-hours">时间范围</label>
        <el-select id="audit-hours" v-model="hours" size="small" :disabled="busy" @change="load">
          <el-option v-for="n in [1, 6, 12, 24, 72, 168, 720]" :key="n" :value="n" :label="`最近 ${n} 小时`" />
          <el-option :value="0" label="全部时间" />
        </el-select>
        <el-button size="small" :disabled="busy" :loading="loading" @click="load">刷新</el-button>
        <span v-if="!loading && !loadError" class="summary" aria-live="polite">
          {{ rows.length }} 条 · 按序号倒序
        </span>
      </div>
      <el-skeleton v-if="loading" :rows="4" />
      <div v-else-if="loadError" class="failed" role="alert">
        审计日志加载失败，请重试。
        <el-button size="small" :disabled="busy" @click="load">重试</el-button>
      </div>
      <el-table v-else :data="rows" row-key="seqNo" size="small" empty-text="所选时间范围内没有可显示的审计记录">
        <el-table-column prop="seqNo" label="序号" width="75" />
        <el-table-column prop="occurredAt" label="时间（北京时间）" width="168" />
        <el-table-column prop="actorName" label="操作人" min-width="150" show-overflow-tooltip />
        <el-table-column prop="enterName" label="租户" min-width="116" show-overflow-tooltip />
        <el-table-column prop="actionName" label="动作" min-width="124" />
        <el-table-column prop="targetText" label="对象" min-width="180" show-overflow-tooltip />
        <el-table-column label="结果" width="88">
          <template #default="{ row }">
            <el-tag size="small" :type="tones[row.resultTone] || 'info'">{{ row.resultText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="链哈希" min-width="128">
          <template #default="{ row }">
            <el-tooltip :content="row.chainHash" placement="top">
              <code tabindex="0">{{ row.chainShort }}</code>
            </el-tooltip>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import opsHttp from '../../api/opsHttp'

const tones = { ok: 'success', warn: 'warning', danger: 'danger' }
const hours = ref(24)
const params = computed(() => hours.value ? { hours: hours.value } : {})
const rows = ref([])
const verify = ref(null)
const loading = ref(false)
const loadError = ref(false)
const exporting = ref(false)
const verifying = ref(false)
const busy = computed(() => loading.value || exporting.value || verifying.value)

onMounted(load)

async function load() {
  loading.value = true
  loadError.value = false
  verify.value = null
  rows.value = []
  try {
    const board = await opsHttp.get('/audit', { params: params.value })
    if (!Array.isArray(board?.rows)) throw new Error('审计列表格式错误')
    rows.value = board.rows
  } catch {
    loadError.value = true
  } finally {
    loading.value = false
  }
}

async function onVerify() {
  verifying.value = true
  verify.value = null
  try {
    const result = await opsHttp.post('/audit/verify')
    if (typeof result?.ok !== 'boolean') throw new Error('校验结果格式错误')
    verify.value = result
  } catch {
    ElMessage.error('未能获取全链校验结果，请重试。')
  } finally {
    verifying.value = false
  }
}

async function onExport() {
  exporting.value = true
  try {
    const data = await opsHttp.get('/audit/export', { params: params.value })
    if (typeof data?.csv !== 'string' || !data.csv) throw new Error('导出内容为空')
    verify.value = null
    const url = URL.createObjectURL(new Blob([data.csv], { type: 'text/csv;charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = data.fileName || 'ops-audit.csv'
    try {
      link.click()
    } finally {
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    }
    ElMessage.success('已发起 CSV 下载')
    await load()
  } catch {
    ElMessage.error('导出失败，请重试。')
  } finally {
    exporting.value = false
  }
}
</script>

<style scoped>
.pagehead, .filters, .actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.pagehead { justify-content: space-between; margin-bottom: 14px; }
.pagehead h2 { margin: 0; font-size: 16px; font-weight: 650; }
.pagehead p, .summary { font-size: 12px; color: #596575; }
.pagehead p { margin: 4px 0 0; line-height: 1.6; }
.actions .el-button + .el-button { margin-left: 0; }
.el-alert { margin-bottom: 12px; }
.card { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; overflow: hidden; }
.filters { padding: 12px 14px; border-bottom: 1px solid #eef2f7; font-size: 13px; }
.filters .el-select { width: 145px; }
.summary { margin-left: auto; }
.el-skeleton { padding: 16px; box-sizing: border-box; }
.failed { padding: 28px 12px; text-align: center; font-size: 13px; color: #b91c1c; }
code { font-family: ui-monospace, Consolas, monospace; font-size: 12px; }
</style>
