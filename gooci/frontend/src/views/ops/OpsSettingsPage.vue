<template>
  <section class="ops-page">
    <header>
      <div><h2>平台参数</h2><p>修改与恢复都会记录操作人及变更前后的值。</p></div>
      <el-button :disabled="busy || !changed.length" @click="openRestore">恢复平台默认</el-button>
    </header>
    <el-alert v-if="failed" type="error" :closable="false" title="参数读取失败，未使用本地默认值。">
      <el-button @click="load">重新加载</el-button>
    </el-alert>
    <el-table v-else v-loading="busy" :data="rows" row-key="paramKey" empty-text="尚未配置平台参数">
      <el-table-column label="参数" min-width="165">
        <template #default="{row}"><strong>{{ row.paramName }}</strong><small>{{ row.paramKey }}</small></template>
      </el-table-column>
      <el-table-column label="当前配置" min-width="250">
        <template #default="{row}">{{ format(row) }} <el-tag v-if="row.drifted" size="small">已调整</el-tag></template>
      </el-table-column>
      <el-table-column label="生效范围" min-width="260">
        <template #default="{row}">{{ row.description }}<small v-if="scope[row.paramKey]">{{ scope[row.paramKey] }}</small></template>
      </el-table-column>
      <el-table-column width="84" label="操作">
        <template #default="{row}"><el-button size="small" @click="openEdit(row)">修改</el-button></template>
      </el-table-column>
    </el-table>
    <el-dialog v-model="show" :title="active ? `修改${active.paramName}` : '恢复平台默认'" width="min(520px, 94vw)" :close-on-click-modal="false" :show-close="!busy" :close-on-press-escape="!busy">
      <template v-if="active">
        <p>{{ active.description }} {{ scope[active.paramKey] }}</p>
        <el-form label-position="top" @submit.prevent>
          <el-form-item v-for="f in active.fields" :key="f.key" :label="f.label">
            <el-select v-if="f.options?.length" v-model="draft[f.key]" :aria-label="f.label">
              <el-option v-for="o in f.options" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <template v-else>
              <el-input-number v-model="draft[f.key]" :min="f.min" :max="f.max" :step="1" step-strictly :aria-label="f.label" />
              <span class="unit">{{ f.unit }}（{{ f.min }}–{{ f.max }}）</span>
            </template>
          </el-form-item>
        </el-form>
        <p>当前：{{ format(active) }}</p>
        <strong>修改后：{{ valid ? format(active,draft) : '请填写有效的整数' }}</strong>
      </template>
      <template v-else>
        <p>勾选要恢复的参数，未选项保持不变。</p>
        <label v-for="r in changed" :key="r.paramKey">
          <input type="checkbox" v-model="selected" :value="r.paramKey"> {{ r.paramName }}
          <small>{{ format(r) }} → {{ format(r,r.defaults) }}</small>
        </label>
      </template>
      <template #footer>
        <el-button :disabled="busy" @click="show=false">取消</el-button>
        <el-button type="primary" :loading="busy" :disabled="!canSave" @click="save">{{ active ? '保存修改' : '恢复所选' }}</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import opsHttp from '../../api/opsHttp'

const scope = {
  'PLT-CODING': '仅保存规则，尚未接入单据生成。',
  'PLT-UPLOAD': '租户容量仅保存。现有上传入口另受单文件 4 MB、请求 8 MB 限制。',
  'PLT-LOGIN': '失败次数按服务实例统计，重启后清空。',
  'PLT-SESSION': 'Web 仅影响新会话，移动端仅保存。',
  'PLT-AIQUOTA': '仅保存额度，尚未接入用量计量。'
}
const rows = ref([]), busy = ref(false), failed = ref(false), show = ref(false)
const draft = ref({}), active = ref(null), selected = ref([])
const changed = computed(() => rows.value.filter(r => r.drifted))
const valid = computed(() => active.value?.fields.every(f => {
  const n = draft.value[f.key]
  return Number.isSafeInteger(n) && (f.options?.length ? f.options.some(o => o.value === n) : n >= f.min && n <= f.max)
}))
const canSave = computed(() => active.value ? valid.value && active.value.fields.some(f => draft.value[f.key] !== active.value.values[f.key]) : selected.value.length > 0)
function format(row, values = row.values) {
  return row.fields.map(f => `${f.label} ${f.options?.find(o => o.value === values[f.key])?.label ?? `${values[f.key]} ${f.unit || ''}`}`).join(' · ')
}
function apply(board) {
  if (!Array.isArray(board?.rows) || board.rows.some(r => !r.fields?.length || !r.values || !r.defaults)) throw Error('参数接口版本不匹配')
  rows.value = board.rows
}
async function load() {
  busy.value = true
  try { apply(await opsHttp.get('/settings')); failed.value = false }
  catch { failed.value = true; rows.value = [] }
  finally { busy.value = false }
}
function openEdit(row) {
  active.value = row
  draft.value = { ...row.values }
  show.value = true
}
function openRestore() {
  active.value = null
  selected.value = []
  show.value = true
}
async function save() {
  if (busy.value || !canSave.value) return
  const row = active.value
  const payload = row ? { paramKey: row.paramKey, values: { ...draft.value }, confirm: true } : { keys: [...selected.value], confirm: true }
  const summary = row ? `${row.paramName}：${format(row)} → ${format(row, payload.values)}` : changed.value.filter(r => payload.keys.includes(r.paramKey)).map(r => r.paramName).join('、')
  busy.value = true
  try {
    const ok = await ElMessageBox.confirm(summary, row ? '确认保存平台参数？' : '确认恢复所选参数？', {confirmButtonText:'确认',cancelButtonText:'取消'}).then(() => true, () => false)
    if (!ok) return
    apply(await opsHttp.post(row ? '/settings' : '/settings/restore', payload))
    show.value = false
    ElMessage.success('参数已更新，变更已记入审计日志')
  } catch { ElMessage.warning('未确认保存结果，请刷新后核对。') }
  finally { busy.value = false }
}
onMounted(load)
</script>

<style scoped>
header {display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap; margin-bottom:16px}
p,small,.unit {color:#526673; line-height:1.65; font-size:13px}
p {margin:0 0 12px}
small,label {display:block; overflow-wrap:anywhere}
label {padding:12px 0; cursor:pointer}
.unit {margin-inline-start:10px}
</style>
