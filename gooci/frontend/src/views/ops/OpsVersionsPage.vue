<template>
  <div class="ops-page">
    <header class="pagehead">
      <div>
        <h2>应用与版本</h2>
        <p class="sub">平台应用和客户自研应用放在同一张表里，靠<b>「类型」</b>那列区分。客户自研不会进平台发版流程，但平台必须看得见。</p>
      </div>
      <div class="right">
        <el-button size="small" type="primary" @click="openCore">＋ 新建平台应用</el-button>
        <el-button size="small" @click="openTenant">上传制品注册</el-button>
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
        <span class="note">客户自研应用的应用码带租户前缀保证全局唯一，这里显示短码</span>
      </div>
      <div class="cb">
        <table>
          <thead>
            <tr>
              <th style="width:150px">应用名称</th>
              <th style="width:100px">应用码</th>
              <th style="width:118px">类型</th>
              <th style="width:84px">最新版本</th>
              <th style="width:80px">状态</th>
              <th>资源数</th>
              <th style="width:96px">已开通租户</th>
              <th style="width:100px">注册时间</th>
              <th style="width:176px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!rows.length">
              <td colspan="9" class="empty">暂无应用。开通记录会进目录；客户自研用右上角登记。</td>
            </tr>
            <tr v-for="row in rows" :key="row.appCode">
              <td>
                <b>{{ row.appName }}</b>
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
                <button v-if="row.appKind === 'TENANT'" class="btn" type="button" @click="openVersion(row)">版本</button>
                <button v-else class="btn" type="button" @click="openMaintain(row)">维护</button>
                <button class="btn danger" type="button" :disabled="retiring === row.appCode" @click="retire(row)">废弃删除</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p class="banner info"><b>两条不同的路</b>：自研（CORE）走上架/灰度/下架，租户跟着升级；<b>客户自研不走上架流程</b>——它由租户自己生成、自己改，平台只做「看得见 + 能停用」。<b>普通下架/停用</b>只改目录状态，已开通租户仍可用。<b>废弃删除</b>按全局应用码把所有已开通租户用户一起下架，应用码不能再用。</p>

    <el-dialog v-model="coreOpen" title="新建平台应用" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">写入平台目录，不自动给租户开通。默认草稿，走上架后再给租户升级。</p>
      <el-form label-width="92px">
        <el-form-item label="应用码" required>
          <el-input v-model="coreForm.appCode" placeholder="例如 WMS" />
        </el-form-item>
        <el-form-item label="应用名称" required>
          <el-input v-model="coreForm.appName" />
        </el-form-item>
        <el-form-item label="版本">
          <el-input v-model="coreForm.versionText" placeholder="可空" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="coreOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitCore">写入目录</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="tenantOpen" title="上传制品注册" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">只让平台看见客户自研应用。不走进上架/灰度/发版。制品文件本轮不入库。</p>
      <el-form label-width="92px">
        <el-form-item label="归属租户" required>
          <el-select v-model="tenantForm.enterId" filterable placeholder="选择租户">
            <el-option v-for="item in enters" :key="item.id" :label="`${item.enterName}（${item.enterCode || item.id}）`" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="短码" required>
          <el-input v-model="tenantForm.shortCode" placeholder="列表显示短码，全局会加租户前缀" />
        </el-form-item>
        <el-form-item label="应用名称" required>
          <el-input v-model="tenantForm.appName" />
        </el-form-item>
        <el-form-item label="版本">
          <el-input v-model="tenantForm.versionText" placeholder="租户当前版本" />
        </el-form-item>
        <el-form-item label="可见状态">
          <el-select v-model="tenantForm.statusFlag">
            <el-option label="已上架" value="listed" />
            <el-option label="灰度" value="gray" />
            <el-option label="停用" value="off" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tenantOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitTenant">登记</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="maintainOpen" title="维护平台应用" width="480px" :close-on-click-modal="false">
      <el-form label-width="92px">
        <el-form-item label="应用码"><span>{{ editForm.appCode }}</span></el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="editForm.appName" />
        </el-form-item>
        <el-form-item label="版本">
          <el-input v-model="editForm.versionText" />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="editForm.statusFlag">
            <el-option label="草稿" value="draft" />
            <el-option label="已上架" value="listed" />
            <el-option label="灰度" value="gray" />
            <el-option label="下架" value="off" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="maintainOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="versionOpen" title="客户自研版本" width="480px" :close-on-click-modal="false">
      <p class="ops-lead">{{ editForm.appName }} 由租户自己改。平台只记当前版本，并可停用。</p>
      <el-form label-width="92px">
        <el-form-item label="短码"><span>{{ editForm.shortCode }}</span></el-form-item>
        <el-form-item label="当前版本">
          <el-input v-model="editForm.versionText" />
        </el-form-item>
        <el-form-item label="可见状态">
          <el-select v-model="editForm.statusFlag">
            <el-option label="已上架" value="listed" />
            <el-option label="灰度" value="gray" />
            <el-option label="停用" value="off" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="versionOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="submitEdit">保存</el-button>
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
const coreOpen = ref(false)
const tenantOpen = ref(false)
const maintainOpen = ref(false)
const versionOpen = ref(false)
const coreForm = reactive({ appCode: '', appName: '', versionText: '' })
const tenantForm = reactive({ enterId: '', shortCode: '', appName: '', versionText: '', statusFlag: 'listed' })
const editForm = reactive({ appCode: '', shortCode: '', appName: '', versionText: '', statusFlag: 'listed' })

const coreCount = computed(() => rows.value.filter((row) => row.appKind !== 'TENANT').length)
const tenantCount = computed(() => rows.value.filter((row) => row.appKind === 'TENANT').length)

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
  try {
    await load()
  } catch { /* 拦截器已提示 */ }
  try {
    enters.value = await opsHttp.get('/enters')
  } catch { /* 登记时再试 */ }
})

function openCore() {
  coreForm.appCode = ''
  coreForm.appName = ''
  coreForm.versionText = ''
  coreOpen.value = true
}
function openTenant() {
  tenantForm.enterId = ''
  tenantForm.shortCode = ''
  tenantForm.appName = ''
  tenantForm.versionText = ''
  tenantForm.statusFlag = 'listed'
  tenantOpen.value = true
}
function fillEdit(row) {
  editForm.appCode = row.appCode
  editForm.shortCode = row.shortCode
  editForm.appName = row.appName
  editForm.versionText = row.versionText || ''
  editForm.statusFlag = row.statusFlag || 'listed'
}
function openMaintain(row) {
  fillEdit(row)
  maintainOpen.value = true
}
function openVersion(row) {
  fillEdit(row)
  versionOpen.value = true
}

async function submitCore() {
  acting.value = true
  try {
    applyBoard(await opsHttp.post('/catalog/core', { ...coreForm }))
    coreOpen.value = false
    ElMessage.success('已写入平台目录')
  } catch { /* 拦截器已提示 */ } finally { acting.value = false }
}
async function submitTenant() {
  acting.value = true
  try {
    applyBoard(await opsHttp.post('/catalog/tenant', { ...tenantForm }))
    tenantOpen.value = false
    ElMessage.success('已登记，不走上架流程')
  } catch { /* 拦截器已提示 */ } finally { acting.value = false }
}
async function submitEdit() {
  acting.value = true
  try {
    applyBoard(await opsHttp.post('/catalog', {
      appCode: editForm.appCode,
      appName: editForm.appName,
      versionText: editForm.versionText,
      statusFlag: editForm.statusFlag
    }))
    maintainOpen.value = false
    versionOpen.value = false
    ElMessage.success('已保存')
  } catch { /* 拦截器已提示 */ } finally { acting.value = false }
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
