<template>
  <div class="ops-page">
    <header class="pagehead">
      <div>
        <div class="title-row">
          <h2>{{ enter?.enterName || '租户详情' }}</h2>
          <span v-if="enter" class="pill" :class="life(enter).type">{{ life(enter).label }}</span>
        </div>
        <p class="sub">{{ enter ? `租户编码 ${enter.enterCode || '—'} · ${[enter.industryName, enter.salesOwner ? '责任销售 ' + enter.salesOwner : null].filter(Boolean).join(' · ') || '—'}` : '加载租户…' }}</p>
      </div>
      <div class="right" v-if="enter">
        <el-button size="small" type="warning" plain :disabled="enter.holdFlag === '1'" @click="holdOpen = true">人工续费</el-button>
        <el-button size="small" plain :disabled="enter.holdFlag !== '1'" @click="unholdOpen = true">解冻</el-button>
        <el-button size="small" type="danger" plain @click="retireOpen = true">注销</el-button>
      </div>
    </header>
    <p v-if="enter?.holdFlag === '1'" class="banner">人工续费：{{ enter.holdReason || '—' }}，复核日 {{ enter.holdUntil || '—' }}。不改实名认证。</p>
    <div class="kpis">
      <div class="kpi">
        <div class="l">席位（已用 / 已购）</div>
        <div class="v" :class="{ danger: seatOver }">{{ seatText }}<small v-if="seatOver">超占</small></div>
      </div>
      <div class="kpi">
        <div class="l">已开通应用</div>
        <div class="v">{{ rows.length }}<small>个 · 对客 {{ visibleCount }}</small></div>
      </div>
      <div class="kpi">
        <div class="l">存储占用</div>
        <div class="v">{{ storage.main }}<small v-if="storage.unit">{{ storage.unit }}</small></div>
      </div>
      <div class="kpi">
        <div class="l">到期</div>
        <div class="v" :class="{ warn: expire.warn }">{{ expire.main }}<small v-if="expire.unit">{{ expire.unit }}</small></div>
      </div>
    </div>
    <div class="split">
    <aside class="card">
      <div class="ch"><h3>基本信息</h3></div>
      <div class="cb" v-if="enter">
        <table class="kv">
          <tbody>
            <tr><td class="note">租户编码</td><td>{{ blank(enter.enterCode) }}</td></tr>
            <tr><td class="note">行业</td><td>{{ blank(enter.industryName) }}</td></tr>
            <tr><td class="note">地区</td><td>{{ blank(enter.regionText) }}</td></tr>
            <tr><td class="note">结算方式</td><td>{{ blank(enter.settleMode) }}</td></tr>
            <tr><td class="note">责任销售</td><td>{{ blank(enter.salesOwner) }}</td></tr>
            <tr><td class="note">最近登录</td><td>{{ clock(enter.lastLoginTime) }}</td></tr>
            <tr><td class="note">认证</td><td>{{ enter.certStatus === '1' ? '已认证' : '未认证' }}</td></tr>
          </tbody>
        </table>
      </div>
      <p v-else class="cb note">加载租户…</p>
      <section v-if="deploymentAvailable" class="deploy">
        <el-form @submit.prevent="saveDeployment">
          <el-form-item label="客户云服务器">
            <el-input v-model="publicOrigin" :disabled="!deploymentLoaded || savingDeployment"
              placeholder="https://公网 IP 或域名[:端口]" />
          </el-form-item>
          <el-button native-type="submit" type="primary" :loading="savingDeployment"
            :disabled="!deploymentLoaded || !publicOrigin.trim()">保存部署地址</el-button>
          <p class="note">首选本机入口；公网 HTTPS 是最次选择。</p>
          <p v-if="deploymentLoaded" class="note">{{ savedOrigin ? `已登记：${savedOrigin}` : '尚未登记' }}</p>
          <p v-else-if="deploymentLoadFailed" class="note">部署地址读取失败，请刷新后重试。</p>
        </el-form>
      </section>
    </aside>
    <div class="card">
      <div class="ch">
        <h3>已开通应用</h3>
        <div class="r">
          <el-button size="small" type="primary" @click="openImplant">开通</el-button>
          <el-button size="small" @click="fillYanweiLocal">填入延伟本机</el-button>
        </div>
      </div>
      <p class="hint">从应用中心选已上架应用开通。下一跳首选本机 <code>http://127.0.0.1:端口</code>。探活「可达」只表示工作台服务能连到目标。关闭对客并保存后，才能删除。</p>
      <el-table :key="route.params.id" :data="rows" row-key="appCode" stripe>
        <el-table-column prop="appName" label="应用" min-width="160" />
        <el-table-column prop="appCode" label="代码" width="140" />
        <el-table-column label="入口" min-width="160" prop="entryPath" />
        <el-table-column label="目标" min-width="240">
          <template #default="{ row }">
            <el-input v-model="row.targetUrl" size="small" :placeholder="targetPlaceholder(row)" />
          </template>
        </el-table-column>
        <el-table-column label="探活" width="120">
          <template #default="{ row }">
            <el-tooltip :content="row.healthHint || healthText(row.health)" placement="top">
              <span>{{ healthText(row.health) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="对客" width="90">
          <template #default="{ row }">
            <el-switch v-model="row.hideFlag" active-value="0" inactive-value="1" />
          </template>
        </el-table-column>
        <el-table-column width="168">
          <template #default="{ row }">
            <el-button type="primary" size="small" @click="save(row)">保存</el-button>
            <el-tooltip :disabled="row.hideFlag === '1'" content="请先关闭对客并保存" placement="top">
              <span>
                <el-button type="danger" size="small" plain :disabled="row.hideFlag !== '1'" @click="remove(row)">删除</el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
      </el-table>
    </div>
    </div>
    <el-dialog
      v-model="implantOpen"
      title="开通应用"
      width="520px"
      class="org-pick-dialog"
      header-class="org-pick-head"
      :close-on-click-modal="false"
    >
      <p class="ops-lead">从应用中心选取。平台应用已上架或灰度即可开通；客户自研只出现本租户已登记且未停用的。</p>
      <el-form label-width="92px">
        <el-form-item label="应用" required>
          <el-select v-model="form.appCode" filterable placeholder="选择应用中心中的应用" :loading="catalogLoading" @change="pickCatalog">
            <el-option
              v-for="item in pickableCatalog"
              :key="item.appCode"
              :label="catalogLabel(item)"
              :value="item.appCode"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="pickedCatalog" label="类型">
          <span>{{ pickedCatalog.appKind === 'TENANT' ? '客户自研' : '自研（CORE）' }} · {{ pickedCatalog.shortCode || pickedCatalog.appCode }}{{ pickedCatalog.versionText ? ' · ' + pickedCatalog.versionText : '' }}</span>
        </el-form-item>
        <el-form-item label="下一跳">
          <el-input v-model="form.targetUrl" placeholder="http://127.0.0.1:端口，公网最次" />
        </el-form-item>
        <el-form-item label="入口路径">
          <el-input v-model="form.entryPath" placeholder="空则 /workbench/ext/代码" />
        </el-form-item>
      </el-form>
      <p v-if="!catalogLoading && !pickableCatalog.length" class="ops-lead">没有可开通的应用。请先在应用与版本登记，且不要选已开通的。</p>
      <template #footer>
        <el-button @click="implantOpen = false">取消</el-button>
        <el-button type="primary" @click="implant">写入开通</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="holdOpen" title="人工续费" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">只改运营状态，不改实名认证。原因只能是欠费、恶意、客户要求或合同终止。</p>
      <el-form label-width="92px">
        <el-form-item label="原因" required>
          <el-select v-model="holdForm.reason">
            <el-option v-for="item in HOLD_REASONS" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="复核日" required>
          <el-date-picker v-model="holdForm.untilDate" type="date" value-format="YYYY-MM-DD" style="width:100%" />
        </el-form-item>
        <el-form-item label="备注" required>
          <el-input v-model="holdForm.remark" type="textarea" maxlength="200" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="holdOpen = false">取消</el-button>
        <el-button type="warning" :loading="acting" @click="submitHold">确认人工续费</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="unholdOpen" title="解冻" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">解除人工续费。若仍未实名认证，列表状态仍是「人工续费」。</p>
      <el-form label-width="92px">
        <el-form-item label="备注" required>
          <el-input v-model="unholdRemark" type="textarea" maxlength="200" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="unholdOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitUnhold">确认解冻</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="retireOpen" title="注销租户" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">软删除，列表不再出现。请手输租户编码 {{ enter?.enterCode }} 二次确认。</p>
      <el-form label-width="92px">
        <el-form-item label="租户编码" required>
          <el-input v-model="retireCode" :placeholder="enter?.enterCode" />
        </el-form-item>
        <el-form-item label="备注" required>
          <el-input v-model="retireRemark" type="textarea" maxlength="200" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="retireOpen = false">取消</el-button>
        <el-button type="danger" :loading="acting" @click="submitRetire">确认注销</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import opsHttp from '../../api/opsHttp'

const HOLD_REASONS = ['欠费', '恶意', '客户要求', '合同终止']
const route = useRoute()
const router = useRouter()
const rows = ref([])
const enters = ref([])
const deploymentAvailable = ref(false)
const deploymentLoaded = ref(false)
const deploymentLoadFailed = ref(false)
const savingDeployment = ref(false)
const publicOrigin = ref('')
const savedOrigin = ref('')
const implantOpen = ref(false)
const catalogRows = ref([])
const catalogLoading = ref(false)
const holdOpen = ref(false)
const unholdOpen = ref(false)
const retireOpen = ref(false)
const acting = ref(false)
const unholdRemark = ref('')
const retireCode = ref('')
const retireRemark = ref('')
const holdForm = reactive({ reason: '', untilDate: '', remark: '' })

const YANWEI_LOCAL = {
  EXT_YANWEI_ARCHIVE: 'http://127.0.0.1:20007/?entry=draw',
  EXT_YANWEI_QUALITY: 'http://127.0.0.1:20007/?entry=qc',
  EXT_YANWEI_ORDER: 'http://127.0.0.1:20007/?entry=order',
  EXT_YANWEI_REPORT: 'http://127.0.0.1:20007/?entry=delivery'
}

function targetPlaceholder(row) {
  return YANWEI_LOCAL[row.appCode] || (row.appCode === 'AI_HUB' ? 'http://127.0.0.1:20009' : 'http://127.0.0.1:端口')
}

function fillYanweiLocal() {
  for (const row of rows.value) {
    const href = YANWEI_LOCAL[row.appCode]
    if (href) row.targetUrl = href
  }
}
const form = reactive({
  appCode: '',
  appName: '',
  targetUrl: '',
  entryPath: ''
})
const enter = computed(() => enters.value.find((item) => item.id === route.params.id))
const openedCodes = computed(() => new Set(rows.value.map((row) => row.appCode)))
const pickableCatalog = computed(() => {
  const enterId = route.params.id
  return catalogRows.value.filter((item) => {
    if (!item.appCode || openedCodes.value.has(item.appCode)) return false
    if (item.statusFlag === 'draft' || item.statusFlag === 'off') return false
    if (item.appKind === 'TENANT' && item.ownerEnterId !== enterId) return false
    return true
  })
})
const pickedCatalog = computed(() => pickableCatalog.value.find((item) => item.appCode === form.appCode))
function catalogLabel(item) {
  const kind = item.appKind === 'TENANT' ? '客户自研' : 'CORE'
  const code = item.shortCode || item.appCode
  return `${item.appName}（${kind} · ${code}）`
}
function pickCatalog(code) {
  const item = catalogRows.value.find((row) => row.appCode === code)
  form.appName = item?.appName || ''
  form.entryPath = `/workbench/ext/${code}`
  form.targetUrl = YANWEI_LOCAL[code] || form.targetUrl
}
const visibleCount = computed(() => rows.value.filter((row) => row.hideFlag !== '1').length)
const seatOver = computed(() => {
  const used = Number(enter.value?.seatUsed)
  const limit = Number(enter.value?.seatLimit)
  return Number.isFinite(used) && Number.isFinite(limit) && used > limit
})
const seatText = computed(() => {
  const used = enter.value?.seatUsed
  const limit = enter.value?.seatLimit
  if (used == null && limit == null) return '—'
  return `${used ?? '—'} / ${limit ?? '—'}`
})
const storage = computed(() => {
  const used = enter.value?.storageUsedGb
  const limit = enter.value?.storageLimitGb
  if (used == null && limit == null) return { main: '—', unit: '' }
  return { main: `${used ?? '—'} / ${limit ?? '—'}`, unit: 'GB' }
})
const expire = computed(() => {
  const date = enter.value?.expireDate
  if (!date) return { main: '—', unit: '', warn: false }
  const end = new Date(`${date}T00:00:00`)
  if (Number.isNaN(end.getTime())) return { main: date, unit: '', warn: false }
  const days = Math.ceil((end - new Date()) / 86400000)
  if (days < 0) return { main: date, unit: '已过期', warn: true }
  return { main: date, unit: `剩 ${days} 天`, warn: days < 30 }
})
const life = (row) => row.certStatus === '1' && row.holdFlag !== '1'
  ? { label: '正常', type: 'ok' }
  : { label: '人工续费', type: 'danger' }
const blank = (value) => (value == null || String(value).trim() === '' ? '—' : value)
function clock(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

async function loadEnters() {
  enters.value = await opsHttp.get('/enters')
}

onMounted(loadEnters)

watch(() => route.params.id, async (enterId, _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  rows.value = []
  implantOpen.value = false
  if (!enterId) return
  try {
    const loaded = await opsHttp.get('/apps', { params: { enterId } })
    if (current) rows.value = loaded
  } catch {
    // The operations client reports the request failure.
  }
}, { immediate: true })

watch(() => route.params.id, async (enterId, _, onCleanup) => {
  let current = true
  onCleanup(() => { current = false })
  deploymentAvailable.value = false
  deploymentLoaded.value = false
  deploymentLoadFailed.value = false
  savingDeployment.value = false
  publicOrigin.value = ''
  savedOrigin.value = ''
  if (!enterId) return
  try {
    const available = await opsHttp.get('/deployments/availability')
    if (!current || !available) return
    deploymentAvailable.value = true
    const deployment = await opsHttp.get(`/deployments/${encodeURIComponent(enterId)}`)
    if (!current) return
    publicOrigin.value = savedOrigin.value = deployment?.publicOrigin ?? ''
    deploymentLoaded.value = true
  } catch {
    if (current) deploymentLoadFailed.value = true
  }
}, { immediate: true })

async function saveDeployment() {
  if (!deploymentLoaded.value || savingDeployment.value || !publicOrigin.value.trim()) return
  const enterId = route.params.id
  savingDeployment.value = true
  try {
    const deployment = await opsHttp.put(`/deployments/${encodeURIComponent(enterId)}`, {
      publicOrigin: publicOrigin.value.trim()
    })
    if (route.params.id !== enterId) return
    publicOrigin.value = savedOrigin.value = deployment.publicOrigin
    ElMessage.success('客户云服务器地址已保存')
  } catch {
    // The operations client reports the request failure.
  } finally {
    if (route.params.id === enterId) savingDeployment.value = false
  }
}

function healthText(code) {
  if (code === 'up') return '可达'
  if (code === 'down') return '未达'
  return '未配'
}

async function openImplant() {
  form.appCode = ''
  form.appName = ''
  form.targetUrl = ''
  form.entryPath = ''
  implantOpen.value = true
  catalogLoading.value = true
  try {
    const board = await opsHttp.get('/catalog')
    catalogRows.value = board?.rows || []
  } catch {
    catalogRows.value = []
  } finally {
    catalogLoading.value = false
  }
}

async function save(row) {
  const enterId = route.params.id
  const targetUrl = row.targetUrl
  const hideFlag = row.hideFlag
  const savedRows = await opsHttp.post('/apps', {
    enterId,
    appCode: row.appCode,
    hideFlag,
    targetUrl
  })
  if (route.params.id !== enterId || !rows.value.includes(row)) return
  const saved = savedRows.find((item) => item.appCode === row.appCode)
  if (saved) {
    if (row.targetUrl === targetUrl) row.targetUrl = saved.targetUrl
    if (row.hideFlag === hideFlag) row.hideFlag = saved.hideFlag
    row.health = saved.health
    row.healthHint = saved.healthHint
  }
  ElMessage.success('已保存')
}

async function remove(row) {
  if (row.hideFlag !== '1') {
    ElMessage.warning('请先关闭对客')
    return
  }
  try {
    await ElMessageBox.confirm(`确认删除「${row.appName || row.appCode}」？仅删除已开通记录，后续可再次开通。`, '删除应用', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  const enterId = route.params.id
  await opsHttp.post('/apps', {
    enterId,
    appCode: row.appCode,
    hideFlag: '1',
    targetUrl: row.targetUrl
  })
  if (route.params.id !== enterId || !rows.value.includes(row)) return
  const updated = await opsHttp.post('/apps/remove', {
    enterId,
    appCode: row.appCode
  })
  if (route.params.id !== enterId) return
  rows.value = updated
  ElMessage.success('已删除')
  await loadEnters()
}

async function implant() {
  if (!form.appCode) {
    ElMessage.warning('请选择应用中心中的应用')
    return
  }
  const enterId = route.params.id
  const updated = await opsHttp.post('/apps/implant', {
    enterId,
    appCode: form.appCode,
    appName: form.appName,
    targetUrl: form.targetUrl,
    entryPath: form.entryPath
  })
  if (route.params.id !== enterId) return
  rows.value = updated
  implantOpen.value = false
  ElMessage.success('已写入开通记录')
  await loadEnters()
}

async function submitHold() {
  acting.value = true
  try {
    const updated = await opsHttp.post('/enters/hold', {
      enterId: route.params.id,
      reason: holdForm.reason,
      untilDate: holdForm.untilDate,
      remark: holdForm.remark
    })
    replaceEnter(updated)
    holdOpen.value = false
    ElMessage.success('已人工续费')
  } catch {
    /* 拦截器已提示 */
  } finally {
    acting.value = false
  }
}

async function submitUnhold() {
  acting.value = true
  try {
    const updated = await opsHttp.post('/enters/unhold', {
      enterId: route.params.id,
      remark: unholdRemark.value
    })
    replaceEnter(updated)
    unholdOpen.value = false
    ElMessage.success('已解冻')
  } catch {
    /* 拦截器已提示 */
  } finally {
    acting.value = false
  }
}

async function submitRetire() {
  acting.value = true
  try {
    await opsHttp.post('/enters/retire', {
      enterId: route.params.id,
      enterCode: retireCode.value,
      remark: retireRemark.value
    })
    retireOpen.value = false
    ElMessage.success('已注销')
    router.push({ path: '/ops/tenants' })
  } catch {
    /* 拦截器已提示 */
  } finally {
    acting.value = false
  }
}

function replaceEnter(updated) {
  const index = enters.value.findIndex((item) => item.id === updated.id)
  if (index >= 0) enters.value.splice(index, 1, updated)
  else enters.value.push(updated)
}
</script>

<style scoped>
.ops-page {
  font: 13px/1.55 -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", "PingFang SC", sans-serif;
  color: #111827;
  -webkit-font-smoothing: antialiased;
}
.pagehead { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 14px; }
.title-row { display: flex; align-items: center; gap: 10px; }
.pagehead h2 { margin: 0; font-size: 16px; font-weight: 650; letter-spacing: .2px; }
.pagehead .sub { margin: 8px 0 0; font-size: 11.5px; color: #6b7280; }
.pagehead .right { margin-left: auto; display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.pill {
  display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 4px;
  font-size: 10.5px; font-weight: 600; border: 1px solid transparent;
}
.pill.ok { color: #15803d; background: #eefaf1; border-color: #bfe6cb; }
.pill.danger { color: #b91c1c; background: #fef2f2; border-color: #f6cfcf; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px 14px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06);
}
.kpi .l { font-size: 11.5px; color: #6b7280; }
.kpi .v { font-size: 21px; font-weight: 650; margin-top: 5px; letter-spacing: .4px; }
.kpi .v small { font-size: 11.5px; font-weight: 400; color: #6b7280; margin-left: 4px; letter-spacing: 0; }
.kpi .v.danger { color: #b91c1c; }
.kpi .v.danger small { color: #b91c1c; }
.kpi .v.warn { color: #b45309; }
.split { display: grid; grid-template-columns: 320px minmax(0, 1fr); gap: 12px; align-items: start; margin-bottom: 16px; }
.card {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06); overflow: hidden;
}
.ch {
  padding: 10px 14px; border-bottom: 1px solid #eef2f7;
  display: flex; align-items: center; gap: 8px;
}
.ch h3 { margin: 0; font-size: 12.5px; font-weight: 600; }
.ch .r { margin-left: auto; display: flex; gap: 6px; align-items: center; }
.cb { padding: 6px 0; }
.kv { width: 100%; border-collapse: collapse; }
.kv td { padding: 9px 14px; border-bottom: 1px solid #eef2f7; font-size: 12px; color: #374151; vertical-align: middle; }
.kv tr:last-child td { border-bottom: 0; }
.kv .note { width: 88px; font-size: 11.5px; color: #6b7280; }
.note { font-size: 11.5px; color: #6b7280; line-height: 1.7; }
.hint { margin: 0; padding: 10px 14px; font-size: 11.5px; color: #6b7280; line-height: 1.7; border-bottom: 1px solid #eef2f7; }
.hint code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11.5px;
  background: #f3f4f6; border: 1px solid #e2e8f0; border-radius: 4px; padding: 0 4px;
}
.deploy { padding: 12px 14px 14px; border-top: 1px solid #eef2f7; }
.banner {
  margin: 0 0 12px; padding: 10px 14px; background: #fff8ec; color: #8a4708;
  border: 1px solid #f3ddb4; border-radius: 7px; font-size: 12px; line-height: 1.6;
}
:deep(.el-table) {
  --el-table-header-bg-color: #fafbfd;
  --el-table-header-text-color: #6b7280;
  --el-table-text-color: #374151;
  --el-table-border-color: #eef2f7;
  font-size: 12px;
}
:deep(.el-table th.el-table__cell) { font-size: 11px; font-weight: 600; }
:deep(.el-button) { font-family: inherit; }
.el-dialog .ops-lead { margin: 0 0 12px; }
.el-form .el-select { width: 100%; }
@media (max-width: 1080px) {
  .split, .kpis { grid-template-columns: 1fr; }
}
</style>
