<template>
  <section class="ops-page">
    <header class="bar">
      <div>
        <h2>{{ home ? '运营首页' : '租户列表' }}</h2>
        <p v-if="!home" class="ops-lead">检索与生命周期入口。状态：已认证且未人工续费为「正常」，未认证或已人工续费为「人工续费」。人工续费不改实名认证。注销为软删除。最近登录取该租户工作台账号最近一次登录。</p>
      </div>
      <div class="actions">
        <el-button type="primary" @click="openCreate">新建租户</el-button>
        <el-button v-if="!home" @click="exportCsv">导出</el-button>
        <el-button :loading="loading" @click="load">刷新数据</el-button>
      </div>
    </header>
    <el-alert v-if="failed" type="error" title="租户数据加载失败，请刷新重试" :closable="false" />
    <template v-else>
      <template v-if="home">
        <dl class="metrics">
          <div v-for="[label, value] in metrics" :key="label">
            <dt>{{ label }}</dt><dd>{{ loading ? '—' : value }}</dd>
          </div>
        </dl>
        <p class="ops-lead">已开通应用按租户累加。智能体用量、近 7 日异常、30 天内到期应用：无独立数据源，不装假。</p>
      </template>
      <div class="panel">
        <div v-if="home" class="bar inner">
          <strong>租户概览</strong><router-link to="/ops/tenants">查看全部租户 →</router-link>
        </div>
        <div v-else class="filters">
          <el-input v-model="query" clearable placeholder="搜索编码、名称、行业、地区或责任销售" aria-label="搜索租户" />
          <el-select v-model="cert" aria-label="状态">
            <el-option label="全部状态" value="all" />
            <el-option label="正常" value="yes" />
            <el-option label="人工续费" value="no" />
          </el-select>
          <el-date-picker v-model="expireRange" type="daterange" value-format="YYYY-MM-DD" start-placeholder="到期起" end-placeholder="到期止" />
          <el-input-number v-model="minApps" :min="0" :controls="false" placeholder="已开通 ≥ n" />
          <el-select v-model="loginWindow" aria-label="最近登录">
            <el-option label="最近登录不限" value="all" />
            <el-option label="今天登录过" value="today" />
            <el-option label="近 7 日登录" value="week" />
            <el-option label="从未登录" value="never" />
          </el-select>
          <el-checkbox v-model="soonExpire">30 天内到期</el-checkbox>
          <el-checkbox v-model="overCap">存在超占</el-checkbox>
          <el-button @click="reset">重置</el-button>
          <span v-if="!loading">共 {{ filtered.length }} 家，其中 {{ certifiedCount }} 家正常</span>
        </div>
        <p v-if="!home" class="hint">到期按租户到期日。30 天内到期应用数、部分受限尚无独立字段，不装假。</p>
        <el-table :data="filtered" row-key="id" :empty-text="loading ? '正在加载…' : rows.length ? '没有符合条件的租户' : '暂无租户'" @row-click="openEnter">
          <el-table-column v-if="!home" prop="enterCode" label="租户编码" min-width="110" />
          <el-table-column prop="enterName" label="租户名称" min-width="168">
            <template #default="{ row }">
              <router-link :to="detail(row)" @click.stop>{{ row.enterName }}</router-link>
              <small>{{ [row.enterCode, row.industryName].filter(Boolean).join(' · ') }}</small>
            </template>
          </el-table-column>
          <el-table-column v-if="!home" prop="industryName" label="行业" min-width="100">
            <template #default="{ row }">{{ blank(row.industryName) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="108">
            <template #default="{ row }">
              <el-tag :type="life(row).type" size="small">{{ life(row).label }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="到期" min-width="140">
            <template #default="{ row }">{{ expireText(row) }}</template>
          </el-table-column>
          <el-table-column v-if="home" label="席位" width="100">
            <template #default="{ row }">{{ ratio(row.seatUsed, row.seatLimit) }}</template>
          </el-table-column>
          <el-table-column v-if="home" label="已开通应用" min-width="200">
            <template #default="{ row }">
              <div v-if="apps(row).length" class="tags">
                <el-tag v-for="name in apps(row).slice(0, 4)" :key="name" size="small" type="info">{{ name }}</el-tag>
                <span v-if="apps(row).length > 4">+{{ apps(row).length - 4 }}</span>
              </div>
              <span v-else>0</span>
            </template>
          </el-table-column>
          <el-table-column v-else label="已开通" width="88">
            <template #default="{ row }">{{ row.appCount || 0 }}</template>
          </el-table-column>
          <el-table-column v-if="!home" label="席位" width="100">
            <template #default="{ row }">{{ ratio(row.seatUsed, row.seatLimit) }}</template>
          </el-table-column>
          <el-table-column v-if="!home" label="存储" width="120">
            <template #default="{ row }">{{ ratio(row.storageUsedGb, row.storageLimitGb, 'GB') }}</template>
          </el-table-column>
          <el-table-column v-if="!home" label="结算" min-width="100">
            <template #default="{ row }">{{ blank(row.settleMode) }}</template>
          </el-table-column>
          <el-table-column v-if="!home" label="责任销售" min-width="100">
            <template #default="{ row }">{{ blank(row.salesOwner) }}</template>
          </el-table-column>
          <el-table-column v-if="!home" label="最近登录" min-width="150">
            <template #default="{ row }">{{ clock(row.lastLoginTime) }}</template>
          </el-table-column>
          <el-table-column v-if="home" label="本月调用" width="100" align="right"><template #default>—</template></el-table-column>
          <el-table-column v-if="home" label="近 7 日异常" width="112" align="right"><template #default>—</template></el-table-column>
          <el-table-column label="详情" width="72" align="center" fixed="right">
            <template #default="{ row }"><router-link :to="detail(row)" @click.stop>详情</router-link></template>
          </el-table-column>
        </el-table>
        <p v-if="home" class="note">这一页只到概览为止。点租户名称或详情进入同一租户页。</p>
        <p v-else class="warn">人工续费 / 解冻 / 注销在租户详情操作。人工续费不改认证；解冻后若仍未认证，列表仍是「人工续费」。注销需手输编码，软删除后不再出现。</p>
      </div>
    </template>
    <el-dialog v-model="createOpen" title="新建租户" width="640px" :close-on-click-modal="false">
      <p class="ops-lead">写入企业主数据，并开一个企业管理员账号（手机号即登录名）。新建后未认证，状态为「人工续费」。不植入应用。</p>
      <el-form label-width="108px">
        <el-form-item label="租户名称" required>
          <el-input v-model="createForm.enterName" maxlength="100" />
        </el-form-item>
        <el-form-item label="租户编码">
          <el-input v-model="createForm.enterCode" maxlength="20" placeholder="空则自动生成" />
        </el-form-item>
        <el-form-item label="行业">
          <el-select v-model="createForm.industryName" clearable placeholder="请选择">
            <el-option v-for="item in INDUSTRIES" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="地区">
          <div class="trio">
            <el-select v-model="createForm.provinceName" placeholder="省" clearable @change="onProvince">
              <el-option v-for="item in REGION_TREE" :key="item.name" :label="item.name" :value="item.name" />
            </el-select>
            <el-select v-model="createForm.cityName" placeholder="市" clearable @change="onCity">
              <el-option v-for="item in cities" :key="item.name" :label="item.name" :value="item.name" />
            </el-select>
            <el-select v-model="createForm.districtName" placeholder="区" clearable>
              <el-option v-for="item in districts" :key="item" :label="item" :value="item" />
            </el-select>
          </div>
        </el-form-item>
        <el-form-item label="详细地址">
          <el-input v-model="createForm.addressText" maxlength="300" />
        </el-form-item>
        <el-form-item label="联系人">
          <el-input v-model="createForm.contactName" maxlength="100" placeholder="空则用管理员姓名" />
        </el-form-item>
        <el-form-item label="管理员姓名" required>
          <el-input v-model="createForm.adminName" maxlength="100" />
        </el-form-item>
        <el-form-item label="管理员手机" required>
          <el-input v-model="createForm.adminMobile" maxlength="11" placeholder="11 位手机，作为工作台登录名" />
        </el-form-item>
        <el-form-item label="初始密码" required>
          <el-input v-model="createForm.loginPassword" type="password" show-password maxlength="64" placeholder="至少 6 位" />
        </el-form-item>
        <el-form-item label="到期日">
          <el-date-picker v-model="createForm.expireDate" type="date" value-format="YYYY-MM-DD" placeholder="可空" style="width:100%" />
        </el-form-item>
        <el-form-item label="席位">
          <div class="duo">
            <el-input-number v-model="createForm.seatUsed" :min="0" :controls="false" placeholder="已用" />
            <span>/</span>
            <el-input-number v-model="createForm.seatLimit" :min="0" :controls="false" placeholder="上限" />
          </div>
        </el-form-item>
        <el-form-item label="存储 GB">
          <div class="duo">
            <el-input-number v-model="createForm.storageUsedGb" :min="0" :precision="1" :controls="false" placeholder="已用" />
            <span>/</span>
            <el-input-number v-model="createForm.storageLimitGb" :min="0" :precision="1" :controls="false" placeholder="上限" />
          </div>
        </el-form-item>
        <el-form-item label="结算">
          <el-select v-model="createForm.settleMode" clearable placeholder="可空">
            <el-option v-for="item in SETTLE" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="责任销售">
          <el-input v-model="createForm.salesOwner" maxlength="50" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import opsHttp from '../../api/opsHttp'
import { INDUSTRIES, REGION_TREE } from '../../data/regions'

const FILTER_KEY = 'gooci-ops-tenant-filters'
const SETTLE = ['预付年付', '后付', '项目制']
const route = useRoute()
const router = useRouter()
const home = computed(() => route.name === 'opsHome')
const rows = ref([])
const loading = ref(true)
const failed = ref(false)
const createOpen = ref(false)
const saving = ref(false)
const emptyCreate = () => ({
  enterName: '', enterCode: '', industryName: '', provinceName: '', cityName: '', districtName: '',
  addressText: '', contactName: '', adminName: '', adminMobile: '', loginPassword: '',
  expireDate: '', seatUsed: undefined, seatLimit: undefined, storageUsedGb: undefined, storageLimitGb: undefined,
  settleMode: '', salesOwner: ''
})
const createForm = reactive(emptyCreate())
let stored = null
try { stored = JSON.parse(sessionStorage.getItem(FILTER_KEY) || 'null') } catch { stored = null }
const query = ref(stored?.query ?? '')
const cert = ref(stored?.cert ?? 'all')
const expireRange = ref(stored?.expireRange ?? null)
const minApps = ref(stored?.minApps ?? undefined)
const loginWindow = ref(stored?.loginWindow ?? 'all')
const soonExpire = ref(!!stored?.soonExpire)
const overCap = ref(!!stored?.overCap)
const normal = row => row.certStatus === '1' && row.holdFlag !== '1'
const life = row => normal(row)
  ? { label: '正常', type: 'success' }
  : { label: '人工续费', type: 'danger' }
const apps = row => Array.isArray(row.appNames) ? row.appNames.filter(Boolean) : []
const blank = (value) => (value == null || String(value).trim() === '' ? '—' : value)
const ratio = (used, limit, unit = '') => {
  if (used == null && limit == null) return '—'
  const suffix = unit ? ` ${unit}` : ''
  return `${used ?? '—'} / ${limit ?? '—'}${suffix}`
}
function expireDays(row) {
  if (!row.expireDate) return null
  const end = new Date(`${row.expireDate}T00:00:00`)
  if (Number.isNaN(end.getTime())) return null
  return Math.ceil((end - new Date()) / 86400000)
}
function expireText(row) {
  const days = expireDays(row)
  if (days == null) return row.expireDate || '—'
  if (days < 0) return `${row.expireDate} · 已过期`
  return `${row.expireDate} · 剩 ${days} 天`
}
function clock(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}
function overLimit(used, limit) {
  return used != null && limit != null && Number(used) > Number(limit)
}
function matchLogin(row) {
  if (loginWindow.value === 'all') return true
  if (!row.lastLoginTime) return loginWindow.value === 'never'
  if (loginWindow.value === 'never') return false
  const time = new Date(row.lastLoginTime).getTime()
  if (Number.isNaN(time)) return false
  const start = new Date()
  start.setHours(0, 0, 0, 0)
  if (loginWindow.value === 'today') return time >= start.getTime()
  return time >= Date.now() - 7 * 86400000
}
const sum = key => rows.value.reduce((total, row) => total + (row[key] || 0), 0)
const certifiedCount = computed(() => filtered.value.filter(normal).length)
const metrics = computed(() => [
  ['租户数', rows.value.length], ['正常', rows.value.filter(normal).length],
  ['已开通应用', sum('appCount')], ['对客可见应用', sum('visibleAppCount')]
])
const filtered = computed(() => {
  if (home.value) return rows.value
  const text = query.value.trim().toLowerCase()
  const [from, to] = expireRange.value || []
  return rows.value.filter(row => {
    const days = expireDays(row)
    return (cert.value === 'all' || normal(row) === (cert.value === 'yes'))
      && [row.enterName, row.enterCode, row.regionText, row.industryName, row.salesOwner].some(val => String(val ?? '').toLowerCase().includes(text))
      && (!from || (row.expireDate && row.expireDate >= from))
      && (!to || (row.expireDate && row.expireDate <= to))
      && (minApps.value == null || (row.appCount || 0) >= minApps.value)
      && (!soonExpire.value || (days != null && days >= 0 && days <= 30))
      && (!overCap.value || overLimit(row.seatUsed, row.seatLimit) || overLimit(row.storageUsedGb, row.storageLimitGb))
      && matchLogin(row)
  })
})
const cities = computed(() => REGION_TREE.find((item) => item.name === createForm.provinceName)?.cities || [])
const districts = computed(() => cities.value.find((item) => item.name === createForm.cityName)?.districts || [])
function persist() {
  sessionStorage.setItem(FILTER_KEY, JSON.stringify({
    query: query.value, cert: cert.value, expireRange: expireRange.value,
    minApps: minApps.value, loginWindow: loginWindow.value, soonExpire: soonExpire.value, overCap: overCap.value
  }))
}
watch([query, cert, expireRange, minApps, loginWindow, soonExpire, overCap], persist)
function reset() {
  query.value = ''
  cert.value = 'all'
  expireRange.value = null
  minApps.value = undefined
  loginWindow.value = 'all'
  soonExpire.value = false
  overCap.value = false
}
async function load() {
  loading.value = true
  failed.value = false
  try {
    const result = await opsHttp.get('/enters')
    if (!Array.isArray(result)) throw new Error('租户列表格式错误')
    rows.value = result
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}
const detail = row => ({ name: 'opsEnter', params: { id: row.id }, query: { from: home.value ? 'home' : 'tenants' } })
function openEnter(row) { router.push(detail(row)) }
function openCreate() {
  Object.assign(createForm, emptyCreate())
  createOpen.value = true
}
function onProvince() {
  createForm.cityName = ''
  createForm.districtName = ''
}
function onCity() {
  createForm.districtName = ''
}
async function submitCreate() {
  saving.value = true
  try {
    const created = await opsHttp.post('/enters', { ...createForm })
    createOpen.value = false
    ElMessage.success(`已创建 ${created.enterCode}`)
    await load()
    router.push({ name: 'opsEnter', params: { id: created.id }, query: { from: home.value ? 'home' : 'tenants' } })
  } catch {
    /* 拦截器已提示 */
  } finally {
    saving.value = false
  }
}
function exportCsv() {
  const header = ['租户编码', '租户名称', '行业', '状态', '到期', '已开通', '席位', '存储', '结算', '责任销售', '最近登录', '地区']
  const lines = filtered.value.map((row) => [
    row.enterCode, row.enterName, row.industryName, life(row).label, expireText(row),
    row.appCount ?? 0, ratio(row.seatUsed, row.seatLimit), ratio(row.storageUsedGb, row.storageLimitGb, 'GB'),
    row.settleMode, row.salesOwner, clock(row.lastLoginTime), row.regionText
  ].map((cell) => `"${String(cell ?? '').replaceAll('"', '""')}"`).join(','))
  const blob = new Blob([`\ufeff${header.join(',')}\n${lines.join('\n')}`], { type: 'text/csv;charset=utf-8' })
  const href = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = href
  link.download = `租户列表-${new Date().toISOString().slice(0, 10)}.csv`
  link.click()
  URL.revokeObjectURL(href)
}
onMounted(load)
</script>

<style scoped>
.bar, .filters { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.bar { justify-content: space-between; margin-bottom: 16px; }
.actions { display: flex; gap: 8px; }
.bar.inner { margin-bottom: 12px; }
.bar h2 { margin: 0; }
.bar .ops-lead, .el-dialog .ops-lead { margin: 8px 0 12px; max-width: 72ch; }
.metrics { display: grid; grid-template-columns: repeat(auto-fit,minmax(min(175px,100%),1fr)); gap: 12px; margin: 0 0 12px; }
.metrics div, .panel { padding: 16px; background: white; border: 1px solid var(--gooci-line); border-radius: 8px; }
dt, .filters span, small { color: var(--gooci-muted); font-size: 13px; }
small { display: block; margin-top: 2px; }
dd { margin: 8px 0 0; font-size: 24px; font-weight: 600; }
.panel { font-size: 14px; font-variant-numeric: tabular-nums; }
.filters { margin-bottom: 10px; }
.filters .el-input { width: min(100%, 290px); }
.filters .el-select { width: 150px; }
.filters .el-input-number { width: 128px; }
.hint { margin: 0 0 12px; padding: 8px 12px; background: #eef6ff; color: #3b6ea8; border-radius: 6px; font-size: 13px; }
.note, .warn { margin: 12px 0 0; padding: 8px 12px; border-radius: 6px; font-size: 13px; }
.note { background: #eef6ff; color: #3b6ea8; }
.warn { background: #fff7e8; color: #9a6b12; }
.tags, .trio, .duo { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.trio .el-select, .el-form .el-select { width: 100%; }
.trio { width: 100%; }
.trio .el-select { flex: 1; min-width: 110px; }
.duo .el-input-number { flex: 1; width: auto; }
a { color: var(--gooci-primary-dark); }
a:hover { text-decoration: underline; }
:deep(.el-table__row) { cursor: pointer; }
:deep(.el-table th.el-table__cell) { background: var(--gooci-canvas); }
</style>
