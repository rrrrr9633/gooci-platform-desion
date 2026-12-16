<template>
  <div class="org-page">
    <header>
      <div class="org-crumb">公司自研系统管理</div>
      <el-button :disabled="busy || loading" @click="load">刷新</el-button>
    </header>
    <el-tabs v-model="tab">
      <el-tab-pane label="待审核" name="pending" />
      <el-tab-pane label="企业自研工具" name="tools" />
      <el-tab-pane label="审核记录" name="history" />
      <el-tab-pane label="定制需求历史" name="requests" />
    </el-tabs>
    <el-skeleton v-if="loading" :rows="5" />
    <p v-else-if="failed" role="alert">{{ failed }} <el-button @click="load">重试</el-button></p>
    <el-table v-else-if="tab === 'tools'" :data="tools" row-key="id" stripe class="org-staff-table" empty-text="暂无企业自研工具，首次审核通过后在这里管理。">
      <el-table-column prop="appName" label="工具名称" min-width="150" />
      <el-table-column label="版本" width="90"><template #default="{row}">{{ row.revision || '—' }}</template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{row}">{{ row.online ? '已上架' : '已下架' }}</template></el-table-column>
      <el-table-column label="使用范围" min-width="135"><template #default="{row}">{{ row.general ? '通用 · 全员可用' : '按账号授权' }}</template></el-table-column>
      <el-table-column label="操作" width="175">
        <template #default="{row}">
          <el-button link type="primary" :disabled="busy" @click="toggle(row)">{{ row.online ? '下架' : '上架' }}</el-button>
          <el-button link type="primary" :disabled="busy" @click="$router.push({name:'appAuth',query:{appCode:row.appCode}})">管理授权</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-table v-else-if="tab === 'requests'" :data="requests" stripe class="org-staff-table" empty-text="本企业尚未提出定制需求">
      <el-table-column prop="reqNo" label="需求号" min-width="145" />
      <el-table-column prop="content" label="需求内容" min-width="230" />
      <el-table-column prop="askedDate" label="提出时间" min-width="125" />
      <el-table-column prop="askCount" label="需求数" width="85" />
      <el-table-column prop="statusText" label="状态" width="115" />
    </el-table>
    <el-table v-else :data="visibleReviews" row-key="reviewId" stripe class="org-staff-table" :empty-text="tab === 'pending' ? '暂无待审核的推送' : '暂无已处理的审核记录'">
      <el-table-column label="工具名称" min-width="150">
        <template #default="{row}">{{ row.appName }}<small>{{ row.appCode }} · {{ row.baseRevision ? `更新至第 ${row.baseRevision + 1} 版` : '首次推送' }}</small></template>
      </el-table-column>
      <el-table-column label="作者" min-width="105"><template #default="{row}">{{ names.get(row.authorId) || row.authorId }}</template></el-table-column>
      <el-table-column label="推送时间" min-width="165"><template #default="{row}">{{ time(row.submittedAt) }}</template></el-table-column>
      <el-table-column v-if="tab === 'pending'" label="操作" width="145">
        <template #default="{row}">
          <el-button link type="primary" :disabled="busy" @click="decide(row,true)">通过</el-button>
          <el-button link type="danger" :disabled="busy" @click="decide(row,false)">驳回</el-button>
        </template>
      </el-table-column>
      <template v-else>
        <el-table-column label="审核人 / 时间" min-width="170"><template #default="{row}">{{ names.get(row.reviewerId) || row.reviewerId }}<small>{{ time(row.reviewedAt) }}</small></template></el-table-column>
        <el-table-column label="审核结果" min-width="155"><template #default="{row}">{{ reviewText[row.status] }}<small>{{ row.reason }}</small></template></el-table-column>
      </template>
    </el-table>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../../api/http'
import { AI_CODES } from '../../api/moduleLaunch'
import { catalog, reviewText, titles } from './toolModel.mjs'

const tab = ref('pending'), busy = ref(false), loading = ref(false), failed = ref('')
const tools = ref([]), requests = ref([]), reviews = ref([]), names = ref(new Map())
const visibleReviews = computed(() => reviews.value.filter(r => (r.status === 'PENDING') === (tab.value === 'pending')))
const time = value => value ? new Date(value).toLocaleString('zh-CN', {hour12:false}) : '—'
let seq = 0
async function load() {
  const request = ++seq
  loading.value = true
  failed.value = ''
  try {
    if (tab.value === 'requests') {
      const rows = await http.get('/console/tools/custom-requests')
      if (request === seq) requests.value = rows
    } else {
      const list = tab.value === 'tools'
      const [data, result] = await Promise.all([http.get('/console/tools/manage'), http.get(list ? '/console/biz/apps' : '/console/tools/reviews')])
      if (request !== seq) return
      names.value = new Map(data.accounts.map(u => [u.userId,u.displayName]))
      if (list) tools.value = catalog(data.tools,result.apps,AI_CODES).filter(t => t.source === titles[3])
      else reviews.value = result
    }
  } catch { if (request === seq) failed.value = '读取失败，请检查登录和管理权限。' }
  finally { if (request === seq) loading.value = false }
}
watch(tab,load,{immediate:true})
async function perform(operation) {
  if (busy.value) return
  busy.value = true
  try {
    await operation()
    ElMessage.success('已更新')
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') failed.value = '操作未确认，记录可能已变更。请刷新核对。'
  } finally { busy.value = false }
}
function toggle(row) {
  perform(async () => {
    const label = row.online ? '下架' : '上架'
    await ElMessageBox.confirm(`确认${label}“${row.appName}”？现有授权将保留。`,label)
    await http.post('/console/tools/batch',{ action:row.online ? 'OFFLINE':'ONLINE', appCodes:[row.appCode] })
  })
}
function decide(row,approve) {
  perform(async () => {
    let reason = ''
    if (approve) {
      await ElMessageBox.confirm(row.baseRevision ? '批准后替换当前版本，保留使用范围和上下架状态。' : '批准后转为企业工具，默认全员可用，个人不再保留副本。',`通过“${row.appName}”`)
    } else {
      const answer = await ElMessageBox.prompt('请填写原因，作者可据此修改并重新提交。',`驳回“${row.appName}”`,{
        inputType:'textarea',inputValidator:v => Boolean(v?.trim()) && v.length <= 500 || '请填写 1 至 500 字的原因'
      })
      reason = answer.value.trim()
    }
    await http.post(`/console/tools/reviews/${encodeURIComponent(row.reviewId)}`,{ approve, reason })
  })
}
</script>

<style scoped>
header { display:flex; align-items:center; justify-content:space-between; gap:12px; flex-wrap:wrap }
small { display:block; color:#425970; overflow-wrap:anywhere }
</style>
