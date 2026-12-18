<template>
  <div class="ops-page">
    <header class="pagehead">
      <div>
        <h2>应用与版本</h2>
        <p class="sub">在目录中登记应用、维护版本和 AI 接口。租户开通、服务地址和员工授权需单独配置。</p>
      </div>
      <div class="right">
        <el-button size="small" type="primary" @click="openCore">＋ 新建平台应用</el-button>
        <el-button size="small" @click="openTenant">登记客户自研应用</el-button>
      </div>
    </header>
    <div class="kpis">
      <div class="kpi">
        <div class="l">应用总数</div>
        <div class="v">{{ rows.length }}<small>个</small></div>
      </div>
      <div class="kpi">
        <div class="l">自研（CORE）</div>
        <div class="v">{{ coreCount }}<small>个</small></div>
      </div>
      <div class="kpi hl">
        <div class="l">客户自研</div>
        <div class="v">{{ tenantCount }}<small>个</small></div>
      </div>
      <div class="kpi">
        <div class="l">覆盖租户</div>
        <div class="v">{{ coverEnterCount }}<small>家</small></div>
      </div>
    </div>
    <div class="card">
      <div class="ch">
        <h3>应用清单</h3>
        <span class="note">客户自研应用显示短码，工作台入口使用带租户前缀的全局应用码。接口数包含已停用的登记项。</span>
      </div>
      <div class="cb" style="overflow-x:auto">
        <table>
          <thead>
            <tr>
              <th style="width:205px">应用名称 / 默认入口</th>
              <th style="width:100px">应用码</th>
              <th style="width:118px">类型</th>
              <th style="width:84px">最新版本</th>
              <th style="width:80px">状态</th>
              <th>资源数</th>
              <th style="width:96px">已开通租户</th>
              <th style="width:100px">注册时间</th>
              <th style="width:226px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!rows.length">
              <td colspan="9" class="empty">暂无应用。可新建平台应用或登记客户自研应用。</td>
            </tr>
            <tr v-for="row in rows" :key="row.appCode">
              <td>
                <b>{{ row.appName }}</b>
                <div class="note" style="overflow-wrap:anywhere;white-space:normal">{{ row.entryPath || `/workbench/ext/${row.appCode}` }}</div>
                <div v-if="row.ownerEnterName" class="owner">归属：{{ row.ownerEnterName }}</div>
              </td>
              <td class="note">{{ row.shortCode || row.appCode }}</td>
              <td>
                <span class="tag" :class="row.appKind === 'TENANT' ? 'info' : 'plain'">
                  {{ row.appKind === 'TENANT' ? '客户自研' : '自研（CORE）' }}
                </span>
              </td>
              <td class="note">{{ row.versionText || '—' }}</td>
              <td><span class="tag" :class="statusTone(row)">{{ statusText(row) }}</span></td>
              <td class="note">{{ row.resourceText || '—' }}</td>
              <td class="num">{{ row.openEnterCount ?? 0 }}</td>
              <td class="note">{{ row.registeredDate || '—' }}</td>
              <td class="acts">
                <button class="btn" type="button" @click="openMaintain(row)">维护</button>
                <button class="btn" type="button" @click="openActions(row)">AI 接口</button>
                <button class="btn danger" type="button" :disabled="retiring === row.appCode" @click="retire(row)">废弃删除</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p class="banner info">登记不会开通应用或授予权限。下架或停用后，AI 不再显示登记项，已开通的工作台入口仍可用。废弃删除会移除所有租户的开通和授权记录，应用码不可复用。</p>

    <el-dialog v-model="appOpen" :title="appTitle" width="min(500px, 94vw)" :close-on-click-modal="false">
      <el-form label-width="92px" :disabled="acting" @submit.prevent="submitApp">
        <el-form-item v-if="mode === 'tenant'" label="归属租户" required>
          <el-select v-model="appForm.enterId" filterable placeholder="选择租户">
            <el-option v-for="item in enters" :key="item.id" :label="`${item.enterName}（${item.enterCode || item.id}）`" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="mode === 'tenant'" label="短码" required>
          <el-input v-model.trim="appForm.shortCode" maxlength="40" placeholder="全局应用码自动加租户前缀" />
        </el-form-item>
        <el-form-item v-else label="应用码" required>
          <el-input v-model.trim="appForm.appCode" :disabled="mode === 'edit'" maxlength="40" placeholder="例如 WMS" />
        </el-form-item>
        <el-form-item label="应用名称" required><el-input v-model.trim="appForm.appName" maxlength="80" /></el-form-item>
        <el-form-item label="版本"><el-input v-model.trim="appForm.versionText" maxlength="40" /></el-form-item>
        <el-form-item label="工作台入口">
          <el-input v-model="appForm.entryPath" maxlength="200" :placeholder="entryHint" />
          <span class="note">留空使用默认入口。仅用于后续开通，不改已有租户配置。</span>
        </el-form-item>
        <el-form-item v-if="mode !== 'core'" label="状态">
          <el-select v-model="appForm.statusFlag">
            <el-option v-if="!tenantApp" label="草稿" value="draft" />
            <el-option label="已上架" value="listed" />
            <el-option label="灰度" value="gray" />
            <el-option :label="tenantApp ? '停用' : '下架'" value="off" />
          </el-select>
        </el-form-item>
        <p v-else class="ops-lead">新建平台应用保存为草稿。上架后可在租户详情中单独开通。</p>
      </el-form>
      <template #footer>
        <el-button :disabled="acting" @click="appOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitApp">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="actionsOpen" title="AI 接口" width="min(800px, 96vw)" :close-on-click-modal="false"
      :show-close="!saving" :close-on-press-escape="!saving" @close="requestId++">
      <p class="ops-lead">{{ selected.appName }} · {{ selected.appCode }}　{{ statusText(selected) }}</p>
      <el-form label-width="88px" @submit.prevent>
        <el-form-item label="所属租户" required>
          <el-select v-model="enterId" filterable :disabled="selected.appKind === 'TENANT' || saving" @change="loadActions">
            <el-option v-for="item in actionTenants" :key="item.id" :label="`${item.enterName}（${item.enterCode || item.id}）`" :value="item.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <p class="note">登记不会发出请求，也不会授予权限。启用后，只有可信部署的 gooci.action.v1 契约与应用版本、动作修订号及接口配置一致，且员工有功能和数据权限时才可执行。写入由员工核对参数后单独确认。</p>
      <p v-if="!enterId">请先选择租户。</p>
      <p v-else-if="loading" role="status">正在读取接口…</p>
      <p v-else-if="!loaded" role="alert">无法读取接口。<el-button @click="loadActions">重试</el-button></p>
      <template v-else>
        <el-table :data="actions" row-key="actionCode" max-height="225" empty-text="该租户尚未登记接口" size="small">
          <el-table-column prop="actionCode" label="动作编号" min-width="120" />
          <el-table-column prop="revision" label="修订号" width="74" />
          <el-table-column label="类型 / 方法" width="120"><template #default="{ row }">{{ row.actionType === 'query' ? '查询' : '提案' }} · {{ row.httpMethod }}</template></el-table-column>
          <el-table-column prop="relativePath" label="相对路径" min-width="140" />
          <el-table-column prop="permission" label="权限" min-width="110" />
          <el-table-column label="状态" width="66"><template #default="{ row }">{{ row.enabled ? '启用' : '停用' }}</template></el-table-column>
          <el-table-column label="操作" width="108" fixed="right"><template #default="{ row }">
            <el-button link type="primary" :disabled="saving" @click="editAction(row)">编辑</el-button>
            <el-button link :disabled="saving" @click="saveAction({ ...row, enabled: !row.enabled })">{{ row.enabled ? '停用' : '启用' }}</el-button>
          </template></el-table-column>
        </el-table>
        <el-divider content-position="left">{{ action.revision ? '编辑接口' : '登记接口' }}</el-divider>
        <el-form label-width="88px" :disabled="saving" @submit.prevent="saveAction(action)">
          <el-form-item label="动作编号" required><el-input v-model="action.actionCode" :disabled="!!action.revision" maxlength="64" placeholder="如 stock.list" /></el-form-item>
          <el-form-item label="类型" required>
            <el-radio-group v-model="action.actionType" @change="action.httpMethod = action.actionType === 'query' ? 'GET' : 'POST'">
              <el-radio value="query" label="query">查询</el-radio><el-radio value="propose" label="propose">写入提案</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="HTTP 方法" required>
            <el-select v-model="action.httpMethod"><el-option v-for="method in methods" :key="method" :value="method" :label="method" /></el-select>
          </el-form-item>
          <el-form-item label="相对路径" required><el-input v-model="action.relativePath" maxlength="200" placeholder="启用须使用 /api/mod/actions/stock/list 这类路径，不含主机或参数" /></el-form-item>
          <el-form-item label="权限" required><el-input v-model="action.permission" maxlength="105" placeholder="ADMIN 或 FUNC:功能角色名" /></el-form-item>
          <el-form-item label="启用"><el-switch v-model="action.enabled" /></el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button :disabled="saving" @click="actionsOpen = false">关闭</el-button>
        <el-button v-if="loaded && action.revision" :disabled="saving" @click="editAction()">取消编辑</el-button>
        <el-button v-if="loaded" type="primary" :loading="saving" @click="saveAction(action)">{{ action.revision ? '保存修改' : '登记接口' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import opsHttp from '../../api/opsHttp'

const rows = ref([])
const enters = ref([])
const coverEnterCount = ref(0)
const acting = ref(false)
const retiring = ref('')
const mode = ref('core')
const appOpen = ref(false)
const appTitle = computed(() => ({ core: '新建平台应用', tenant: '登记客户自研应用', edit: '维护应用' })[mode.value])
const tenantApp = ref(false)
const appForm = ref({})
const entryHint = computed(() => {
  const form = appForm.value
  const tenant = enters.value.find(item => item.id === form.enterId)
  const prefix = tenant?.enterCode || tenant?.id?.replaceAll('-', '').slice(0, 8)
  const code = mode.value === 'tenant' && prefix && form.shortCode ? `${prefix}_${form.shortCode}` : form.appCode
  return `/workbench/ext/${code || '全局应用码'}`
})
const coreCount = computed(() => rows.value.filter(row => row.appKind !== 'TENANT').length)
const tenantCount = computed(() => rows.value.length - coreCount.value)

function statusText(row) {
  const flag = row?.statusFlag
  if (flag === 'off') return row.appKind === 'TENANT' ? '停用' : '下架'
  return ({ listed: '已上架', gray: '灰度', draft: '草稿' })[flag] || flag || '—'
}
function statusTone(row) {
  return ({ listed: 'ok', gray: 'info', draft: 'plain', off: 'plain' })[row?.statusFlag] || 'plain'
}

function applyBoard(board) {
  rows.value = board?.rows || []
  coverEnterCount.value = board?.coverEnterCount || 0
}
async function load() {
  applyBoard(await opsHttp.get('/catalog'))
}
onMounted(async () => {
  try { await load() } catch { /* 拦截器已提示 */ }
  try { enters.value = await opsHttp.get('/enters') } catch { /* 拦截器已提示 */ }
})

function openCore() { showApp('core') }
function openTenant() { showApp('tenant') }
function openMaintain(row) { showApp('edit', row) }
function showApp(kind, row = {}) {
  if (acting.value) return
  mode.value = kind
  tenantApp.value = kind === 'tenant' || row.appKind === 'TENANT'
  appForm.value = {
    appName: row.appName || '', versionText: row.versionText || '', entryPath: row.entryPath || '',
    ...(kind === 'tenant' ? { enterId: '', shortCode: '' } : { appCode: row.appCode || '' }),
    ...(kind === 'core' ? {} : { statusFlag: row.statusFlag || 'listed' })
  }
  appOpen.value = true
}
async function submitApp() {
  if (acting.value) return
  const form = { ...appForm.value }
  if (!form.appName || !(form.appCode || (form.enterId && form.shortCode))) {
    return ElMessage.warning('请填写应用名称、编号及归属租户（客户自研）')
  }
  acting.value = true
  try {
    const url = mode.value === 'edit' ? '/catalog' : `/catalog/${mode.value}`
    applyBoard(await opsHttp.post(url, form))
    appOpen.value = false
    ElMessage.success('应用目录已保存')
  } catch { /* 拦截器已提示 */ } finally { acting.value = false }
}

const actionsOpen = ref(false)
const selected = ref({})
const enterId = ref('')
const actionTenants = computed(() => selected.value.appKind === 'TENANT'
  ? enters.value.filter(item => item.id === selected.value.ownerEnterId) : enters.value)
const actions = ref([])
const action = ref({})
const loaded = ref(false)
const loading = ref(false)
const saving = ref(false)
const methods = computed(() => action.value.actionType === 'query' ? ['GET'] : ['POST', 'PUT', 'PATCH', 'DELETE'])
let requestId = 0
function editAction(row) {
  action.value = row ? { ...row } : {
    actionCode: '', actionType: 'query', httpMethod: 'GET', relativePath: '', permission: '', enabled: false, revision: 0
  }
}
function openActions(row) {
  selected.value = row
  enterId.value = row.appKind === 'TENANT' ? row.ownerEnterId : ''
  actionsOpen.value = true
  loadActions()
}
async function loadActions() {
  const id = ++requestId
  actions.value = []
  loaded.value = false
  loading.value = false
  editAction()
  if (!enterId.value) return
  loading.value = true
  try {
    const params = { enterId: enterId.value, appCode: selected.value.appCode }
    const result = await opsHttp.get('/catalog/actions', { params })
    if (id !== requestId) return
    actions.value = result
    loaded.value = true
  } catch { /* 保持不可编辑，允许重试 */ } finally {
    if (id === requestId) loading.value = false
  }
}
async function saveAction(row) {
  if (!loaded.value || saving.value || !enterId.value) return
  if (!/^[A-Za-z][A-Za-z0-9_-]*(\.[A-Za-z0-9_-]+)*$/.test(row.actionCode)) {
    return ElMessage.warning('动作编号须以字母开头，可用字母、数字、下划线、短横线和分段点号')
  }
  if (!/^(\/[A-Za-z0-9_-]+)+$/.test(row.relativePath)) return ElMessage.warning('请输入不含主机、参数或编码的安全相对路径')
  if (row.enabled && !/^\/api\/mod\/actions(\/[A-Za-z0-9_-]+)+$/.test(row.relativePath)) {
    return ElMessage.warning('启用前请将路径改为 /api/mod/actions/ 下的业务接口，例如 /api/mod/actions/stock/list')
  }
  if (!/^(ADMIN|FUNC:[\p{L}\p{N}_（）() -]{1,100})$/u.test(row.permission) || row.permission !== row.permission.trimEnd()) {
    return ElMessage.warning('权限须为 ADMIN 或 FUNC:功能角色名')
  }
  saving.value = true
  try {
    actions.value = await opsHttp.post('/catalog/actions', {
      ...row, appCode: selected.value.appCode, enterId: enterId.value
    })
    if (action.value.actionCode === row.actionCode) editAction()
    ElMessage.success(row.enabled ? '登记项已启用，未增加授权' : '已保存为停用状态')
    if (!row.revision) await load()
  } catch { /* 拦截器已提示 */ } finally { saving.value = false }
}
async function retire(row) {
  if (!row?.appCode || retiring.value) return
  try {
    await ElMessageBox.confirm(
      `确认废弃删除「${row.appName || row.shortCode || row.appCode}」？全局码 ${row.appCode}。所有已开通租户用户将下架，该应用码不能再用。`,
      '废弃删除',
      { type: 'warning', confirmButtonText: '废弃删除', cancelButtonText: '取消', distinguishCancelAndClose: true }
    )
  } catch {
    return
  }
  retiring.value = row.appCode
  try {
    applyBoard(await opsHttp.post('/catalog/retire', { appCode: row.appCode }))
    ElMessage.success('已废弃删除')
  } catch { /* 拦截器已提示 */ } finally {
    retiring.value = ''
  }
}
</script>

<style scoped>
.ops-page {
  font: 13px/1.55 -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", "PingFang SC", sans-serif;
  color: #111827;
  -webkit-font-smoothing: antialiased;
}
.pagehead { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 14px; }
.ops-page .pagehead h2 { margin: 0; font-size: 16px; font-weight: 650; letter-spacing: .2px; }
.pagehead .sub { margin: 3px 0 0; font-size: 11.5px; color: #6b7280; max-width: 720px; }
.pagehead .right { margin-left: auto; display: flex; gap: 8px; flex-wrap: wrap; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px 14px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06);
}
.kpi.hl { border-color: #c7d9fb; background: linear-gradient(180deg, #f7faff, #fff); }
.kpi .l { font-size: 11.5px; color: #6b7280; }
.kpi .v { font-size: 21px; font-weight: 650; margin-top: 5px; letter-spacing: .4px; }
.kpi .v small { font-size: 11.5px; font-weight: 400; color: #6b7280; margin-left: 4px; letter-spacing: 0; }
.card {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06); overflow: hidden;
}
.ch {
  padding: 10px 14px; border-bottom: 1px solid #eef2f7;
  display: flex; align-items: center; gap: 8px;
}
.ch h3 { margin: 0; font-size: 12.5px; font-weight: 600; }
.ch .note { margin-left: auto; }
.cb { overflow: auto; }
table { width: 100%; border-collapse: collapse; }
th {
  text-align: left; font-size: 11px; font-weight: 600; color: #6b7280; background: #fafbfd;
  padding: 8px 12px; border-bottom: 1px solid #e2e8f0; white-space: nowrap;
}
td { padding: 9px 12px; border-bottom: 1px solid #eef2f7; font-size: 12px; color: #374151; vertical-align: middle; }
tbody tr:last-child td { border-bottom: 0; }
tbody tr:hover { background: #fbfcfe; }
td.num { text-align: right; font-variant-numeric: tabular-nums; }
td.empty { text-align: center; color: #6b7280; padding: 28px 12px; }
.owner { font-size: 10.5px; color: #6b7280; margin-top: 2px; }
.note { font-size: 11.5px; color: #6b7280; }
.tag {
  display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 4px;
  font-size: 10.5px; font-weight: 600; white-space: nowrap; border: 1px solid transparent;
}
.tag.ok { color: #15803d; background: #eefaf1; border-color: #bfe6cb; }
.tag.info { color: #1d4ed8; background: #eff5ff; border-color: #c7d9fb; }
.tag.plain { color: #6b7280; background: #f6f8fb; border-color: #e2e8f0; }
.acts { display: flex; gap: 6px; flex-wrap: nowrap; white-space: nowrap; align-items: center; }
.btn {
  height: 26px; padding: 0 9px; font: inherit; font-size: 11.5px; color: #111827;
  border: 1px solid #e2e8f0; border-radius: 6px; background: #fff; cursor: pointer; white-space: nowrap; flex-shrink: 0;
}
.btn:hover { border-color: #c7d9fb; background: #f7faff; }
.btn.danger { color: #b91c1c; border-color: #f6cfcf; background: #fef2f2; }
.btn.danger:hover { border-color: #fecaca; background: #fee2e2; }
.btn:disabled { opacity: .55; cursor: not-allowed; }
.banner {
  margin: 12px 0 0; padding: 10px 14px; border-radius: 7px; font-size: 12px; line-height: 1.6;
  border: 1px solid #c7d9fb; background: #eff5ff; color: #1e40af;
}
.el-dialog .ops-lead { margin: 0 0 12px; font-size: 12px; color: #6b7280; line-height: 1.6; }
.el-form .el-select { width: 100%; }
@media (max-width: 1080px) { .kpis { grid-template-columns: 1fr 1fr; } }
</style>
