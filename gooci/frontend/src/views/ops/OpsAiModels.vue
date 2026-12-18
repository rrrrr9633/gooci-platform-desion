<template>
  <el-button size="small" plain @click="open('grant')">企业模型授权</el-button>
  <el-button size="small" plain @click="open('providers')">企业模型密钥</el-button>
  <el-dialog :model-value="!!mode" append-to-body destroy-on-close width="min(660px,94vw)"
    :title="`${mode === 'grant' ? '模型授权' : '企业模型密钥'} · ${company}`"
    :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="close">
    <div v-loading="busy" class="models">
      <p v-if="failed" role="alert">读取失败，请关闭后重试。未更改任何配置。</p>
      <template v-else-if="editor">
        <p>仅对已开通经典 AI 且有使用权限的员工生效。停用或未配置本企业密钥的供应商不会出现在员工端。</p>
        <section v-for="(label, provider) in labels" :key="provider">
          <strong>{{ label }}</strong>
          <el-tag size="small" :type="ready(provider) ? 'success' : 'info'">{{ ready(provider) ? '可用' : '暂不可用' }}</el-tag>
          <el-checkbox-group v-model="selected" :disabled="busy" @change="syncDefault">
            <el-checkbox v-for="o in options(provider)" :key="o.route" :label="o.route">{{ o.route.split('/')[1] }}</el-checkbox>
          </el-checkbox-group>
        </section>
        <label>企业默认模型</label>
        <el-select v-model="preferred" :disabled="busy || !selected.length" placeholder="请选择默认模型">
          <el-option v-for="r in selected" :key="r" :value="r" :label="r" />
        </el-select>
        <p role="status">{{ hint }}</p>
      </template>
      <template v-else-if="providers.length">
        <el-alert :title="`密钥仅供「${company}」使用，不影响其他企业。保存密钥不会自动授予模型权限。`" :closable="false" type="info" />
        <section v-for="s in providers" :key="s.provider">
          <strong>{{ labels[s.provider] }}</strong>
          <el-tag :type="s.enabled && s.configured ? 'success' : 'info'">{{ s.enabled ? '启用' : '停用' }} · {{ s.configured ? '密钥已配置' : '无可用密钥' }}</el-tag>
          <el-input v-if="s.writable" v-model="keys[s.provider]" type="password" autocomplete="new-password" :maxlength="4096"
            :disabled="busy" :aria-label="labels[s.provider] + ' 新密钥'" placeholder="仅新增或更换时输入本企业的新密钥" />
          <p v-else>请先在 GOOCI 后端配置 GOOCI_AI_MASTER_KEY，再录入企业密钥。</p>
          <div>
            <el-button type="primary" size="small" :disabled="busy || !s.writable || !keys[s.provider]?.trim()" @click="update(s, 'replace')">保存密钥并启用</el-button>
            <el-button size="small" :disabled="busy || (!s.enabled && !s.configured)" @click="update(s,'toggle')">{{ s.enabled ? '停用并保留密钥' : '重新启用' }}</el-button>
            <el-button size="small" type="danger" plain :disabled="busy || !s.configured" @click="update(s,'clear')">清除密钥</el-button>
          </div>
        </section>
      </template>
    </div>
    <template #footer>
      <el-button :disabled="busy" @click="close">关闭</el-button>
      <el-button v-if="editor" type="primary" :loading="busy" @click="save">保存企业授权</el-button>
    </template>
  </el-dialog>
  <el-button size="small" plain @click="openDevelopers">自研系统权限</el-button>
  <el-dialog v-model="devVisible" append-to-body destroy-on-close width="min(640px,94vw)"
    :title="`自研系统权限 · ${company}`" :close-on-click-modal="false" :close-on-press-escape="!devBusy"
    :show-close="!devBusy" @closed="clearDevelopers">
    <el-alert type="info" :closable="false" title="默认关闭。开启后，具有经典 AI 使用权限的员工可在对话中直接建项目、提交定制需求并使用自研系统管理。关闭不删除项目，也不影响普通聊天。" />
    <el-input v-model="devSearch" clearable placeholder="按姓名或工号查找员工" style="margin: 16px 0 8px" />
    <el-table v-loading="devBusy" :data="devRows" max-height="380" row-key="id" :empty-text="devFailed ? '读取失败，请关闭后重试' : '暂无匹配员工'">
      <el-table-column prop="name" label="员工" />
      <el-table-column prop="code" label="工号" />
      <el-table-column label="自研系统" width="140">
        <template #default="{ row }">
          <el-switch :model-value="developerIds.has(row.id)" :disabled="devBusy || devFailed"
            :aria-label="`${row.name} 自研系统权限`" active-text="开启" inactive-text="关闭"
            @change="enabled => setDeveloper(row, enabled)" />
        </template>
      </el-table-column>
    </el-table>
    <template #footer><el-button :disabled="devBusy" @click="devVisible = false">关闭</el-button></template>
  </el-dialog>
</template>

<script setup>
import { computed, ref, onBeforeUnmount, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../../api/opsHttp'

const props = defineProps({ enterprise: { type: String, required: true }, name: String })
const devVisible = ref(false), devBusy = ref(false), devFailed = ref(false)
const devUsers = ref([]), devSearch = ref(''), developerIds = ref(new Set())
const devRows = computed(() => {
  const q = devSearch.value.trim().toLowerCase()
  return devUsers.value.filter(u => `${u.name || ''} ${u.code || ''}`.toLowerCase().includes(q))
})
let devRevision = 0
function clearDevelopers() {
  devRevision++
  devVisible.value = devBusy.value = devFailed.value = false
  devUsers.value = []; developerIds.value = new Set(); devSearch.value = ''
}
watch(() => props.enterprise, clearDevelopers, { flush: 'sync' })
onBeforeUnmount(clearDevelopers)
async function openDevelopers() {
  if (!props.enterprise || devBusy.value || devVisible.value) return
  const rev = ++devRevision
  devVisible.value = devBusy.value = true
  try {
    const [options, ids] = await Promise.all([http.get(`${base.value}/options`), http.get(`${base.value}/developers`)])
    if (rev !== devRevision) return
    if (!Array.isArray(options?.users) || !Array.isArray(ids)) throw new Error('员工列表不可用')
    devUsers.value = options.users
    developerIds.value = new Set(ids)
  } catch { if (rev === devRevision) devFailed.value = true }
  finally { if (rev === devRevision) devBusy.value = false }
}
async function setDeveloper(row, enabled) {
  if (!devVisible.value || devBusy.value || devFailed.value || typeof enabled !== 'boolean') return
  const rev = devRevision, url = `${base.value}/developers`
  devBusy.value = true
  try {
    const action = enabled ? '开启' : '关闭'
    if (!await confirm(`确认${action}「${company.value}」员工 ${row.name}（${row.code || row.id}）的自研系统权限？`)) return
    if (rev !== devRevision) return
    const ids = await http.post(url, { userId: row.id, enabled })
    if (rev === devRevision) {
      developerIds.value = new Set(ids)
      ElMessage.success(`自研系统权限已${action}`)
    }
  } catch { if (rev === devRevision) devFailed.value = true }
  finally { if (rev === devRevision) devBusy.value = false }
}
const labels = { 'deepseek-official': 'DeepSeek 官方', custom: '自定义 · custom' }
const company = computed(() => props.name || props.enterprise)
const base = computed(() => `/enters/${encodeURIComponent(props.enterprise)}/ai`)
const mode = ref(''), busy = ref(false), failed = ref(false)
const editor = ref(null), selected = ref([]), preferred = ref(null)
const providers = ref([]), keys = ref({})
const options = p => editor.value.options.filter(o => o.route.startsWith(p + '/'))
const ready = p => options(p).some(o => o.configured)
const hint = computed(() => {
  const active = editor.value.options.filter(o => o.configured && selected.value.includes(o.route))
  if (!active.length) return '按当前配置，员工将没有可用模型。'
  return active.some(o => o.route === preferred.value) ? `当前可用 ${active.length} 个模型。` : '默认模型暂不可用，将自动使用其他已授权的可用模型。'
})
function syncDefault() {
  if (!selected.value.includes(preferred.value)) preferred.value = selected.value[0] ?? null
}
let revision = 0
function close() {
  revision++
  keys.value = {}; providers.value = []; editor.value = null
  selected.value = []; preferred.value = null
  mode.value = ''; busy.value = false
}
onBeforeUnmount(close)
watch(() => props.enterprise, close, { flush: 'sync' })
async function open(tab) {
  if (mode.value || !props.enterprise) return
  const rev = ++revision
  mode.value = tab; busy.value = true; failed.value = false
  try {
    const data = await http.get(`${base.value}/${tab === 'grant' ? 'models' : 'providers'}`)
    if (rev !== revision) return
    if (tab === 'providers') providers.value = data
    else {
      selected.value = [...data.grant.routes]; preferred.value = data.grant.defaultRoute
      editor.value = data
    }
  } catch { if (rev === revision) failed.value = true }
  finally { if (rev === revision) busy.value = false }
}
async function confirm(text) {
  return ElMessageBox.confirm(text, '确认变更', { type:'warning', confirmButtonText:'确认', cancelButtonText:'取消' }).then(() => true, () => false)
}
async function save() {
  if (busy.value || !editor.value) return
  const rev = revision
  busy.value = true
  try {
    const removed = editor.value.grant.routes.filter(r => !selected.value.includes(r))
    if (removed.length && !await confirm(`将撤销 ${company.value} 的 ${removed.length} 个模型授权，是否继续？`)) return
    if (rev !== revision) return
    await http.post(`${base.value}/models`, {routes:selected.value, defaultRoute:preferred.value})
    if (rev === revision) { ElMessage.success('企业模型授权已保存'); close() }
  } catch { /* opsHttp reports the error */ }
  finally { if (rev === revision) busy.value = false }
}
async function update(s, action) {
  if (busy.value || mode.value !== 'providers' || !props.enterprise) return
  const rev = revision
  const p = s.provider
  const url = `${base.value}/providers/${encodeURIComponent(p)}`
  const clear = action === 'clear'
  const replace = action === 'replace'
  const enabled = replace || (!clear && !s.enabled)
  const verb = clear ? '清除密钥并停用' : replace ? '保存新密钥并启用' : enabled ? '重新启用' : '停用并保留密钥'
  busy.value = true
  try {
    if (!await confirm(`${labels[p]}：${verb}。仅影响「${company.value}」，是否继续？`) || rev !== revision) return
    const body = { enabled, clear }
    if (replace) {
      const key = keys.value[p]?.trim()
      if (!s.writable || !key) return
      body.key = key
    }
    keys.value = {}
    const result = await http.post(url, body)
    if (rev === revision) {
      providers.value = result
      ElMessage.success(`「${company.value}」的模型密钥设置已更新`)
    }
  } catch { /* opsHttp reports the error */ }
  finally { if (rev === revision) { keys.value = {}; busy.value = false } }
}
</script>

<style scoped>
.models { display: grid; gap: 12px; min-height: 90px; }
.models p { margin: 0; line-height: 1.6; color: var(--el-text-color-secondary); }
.models section { border: 1px solid var(--el-border-color); border-radius: 8px; padding: 14px; }
.models strong { margin-right: 10px; }
.models .el-input, .models .el-checkbox-group { margin: 10px 0; }
.models .el-checkbox-group { display: flex; flex-wrap: wrap; }
.models .el-select { width: 100%; }
</style>
