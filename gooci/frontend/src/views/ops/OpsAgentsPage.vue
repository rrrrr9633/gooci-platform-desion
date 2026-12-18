<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../../api/opsHttp'

const tab = ref('system'), tenant = ref(''), scope = computed(() => tab.value === 'system' ? '@system' : tenant.value)
const info = ref({ tenants: [], builtins: [], pending: [] }), versions = ref([])
const latest = computed(() => versions.value.filter((v,i,all) => all.findIndex(x => x.skill_id === v.skill_id) === i))
const triggers = { frontend: '前端开发', project: '自研项目', always: '每次任务', manual: '手动选择' }
const builtinNames = { 'taste-skill': 'Taste 前端设计', 'gooci-data': 'GOOCI 数据对接' }
const dialog = ref(''), form = ref({}), target = ref(''), staff = ref([]), search = ref('')
const visibleStaff = computed(() => staff.value.filter(x => `${x.name} ${x.code}`.includes(search.value.trim())))
const history = ref([]), detail = ref(null), previous = ref(null), reason = ref(''), busy = ref(false)
const published = computed(() => {
  const rows = dialog.value === 'policy' ? versions.value : history.value
  return rows.find(v => v.revision_id === form.value.published_revision && v.approved === true)
})
// versions 目前未返回审核表的权限列。仅在本页保留成功提交的快照，不用于预填下一次审核。
const reviewedHere = new Map()
const permissionLabels = {
  python: 'Python', javascript: 'JavaScript', attachments: '读取附件', output: '生成成果文件',
  query: '业务查询', write: '业务写入提案（需员工确认）'
}
function approvalSummary(row) {
  if (row.approved !== true) return '—'
  if (target.value === '@system') return '无（系统默认）'
  let grants = {
    python: row.run_python, javascript: row.run_js, attachments: row.allow_input, output: row.allow_output,
    query: row.allow_query, write: row.allow_write, memory: row.memory_mb, seconds: row.timeout_s
  }
  const keys = Object.keys(permissionLabels)
  let source = ''
  if (!keys.some(key => typeof grants[key] === 'boolean')) {
    const saved = reviewedHere.get(row.revision_id)
    if (saved?.tenant !== target.value) return '接口未返回权限明细'
    grants = saved.sandbox
    source = '（本页审核提交值）'
  }
  const labels = keys.filter(key => grants[key] === true).map(key => permissionLabels[key])
  if ((grants.python || grants.javascript) && grants.memory && grants.seconds) {
    labels.push(`${grants.memory} MB / ${grants.seconds} 秒`)
  }
  if (keys.some(key => typeof grants[key] !== 'boolean')) labels.push('部分权限未返回')
  return (labels.join('、') || '未授予任何权限') + source
}
const route = id => `/skills/${encodeURIComponent(id)}`
const date = t => new Date(t).toLocaleString()
const status = r => r.approved == null ? '待审核' : r.approved ? '已通过' : '已驳回'
const owner = id => id === '@system' ? '系统默认' : info.value.tenants.find(x => x.id === id)?.name || id
const files = p => new Map(p ? [['SKILL.md', p.instructions], ...p.files.map(f => [f.path, f.content])] : [])
const changes = computed(() => {
  const old = files(previous.value), next = files(detail.value)
  return [...new Set([...next.keys(),...old.keys()])].map(path => ({ path, old: old.get(path), current: next.get(path),
    change: !old.has(path) ? '新增' : !next.has(path) ? '删除' : old.get(path) !== next.get(path) ? '修改' : '无变化' }))
})
const runs = ref([]), auditVisible = ref(false)
const states = { running:'执行中', failed:'失败', completed:'已完成', timeout:'超时', revoked:'已撤权', cancelled:'已取消', queued:'排队中' }
let auditSeq = 0
watch([tab, tenant], () => { ++auditSeq; auditVisible.value = false; runs.value = [] })
async function showRuns() {
  if (tab.value !== 'tenant' || !tenant.value) return
  const id = tenant.value, n = ++auditSeq
  runs.value = []
  const rows = await http.get(`${route(id)}/runs`)
  if (n !== auditSeq || tab.value !== 'tenant' || id !== tenant.value) return
  runs.value = rows
  auditVisible.value = true
}
let seq = 0
async function refresh() {
  const n = ++seq, id = scope.value
  versions.value = []
  const data = await http.get('/skills')
  if (n !== seq) return
  info.value = data
  if (tab.value !== 'review' && id) {
    const rows = await http.get(`${route(id)}/versions`)
    if (n === seq) versions.value = rows
  }
}
watch([tab, tenant], refresh, { immediate:true })
async function run(fn) {
  if (busy.value) return
  busy.value = true
  try { await fn() } finally { busy.value = false }
}
async function save(path, body) {
  await http.post(path, body)
  dialog.value = ''
  ElMessage.success('已保存')
  await refresh()
}
function edit(row) {
  target.value = scope.value
  form.value = { skill: row?.skill_id, name: row?.name || '', trigger: row?.trigger_kind || 'frontend', text: '', archive: '' }
  run(async () => {
    if (row) {
      const pkg = await http.get(`${route(target.value)}/versions/${row.revision_id}`)
      form.value.text = pkg.instructions
      form.value.replaceZip = row.bundled
    }
    dialog.value = 'edit'
  })
}
async function loadFile(e) {
  const file = e.target.files[0]
  if (!file) return
  e.target.value = ''
  if (file.size > 716800) return ElMessage.warning('文件不能超过 700 KiB')
  await run(async () => {
    const bytes = new Uint8Array(await file.arrayBuffer())
    if (/\.zip$/i.test(file.name)) {
      let raw = ''
      for (const byte of bytes) raw += String.fromCharCode(byte)
      form.value.archive = btoa(raw)
      form.value.text = ''
    } else {
      form.value.text = await file.text()
      form.value.archive = ''
    }
    form.value.filename = file.name
  })
}
function inspect(id, row, list = false) {
  run(async () => {
    const rows = (await http.get(`${route(id)}/versions`)).filter(x => x.skill_id === row.skill_id)
    target.value = id
    history.value = rows
    if (list) { dialog.value = 'history'; return }
    const idx = rows.findIndex(x => x.revision_id === row.revision_id)
    if (idx < 0) return ElMessage.error('版本不存在')
    const open = r => r ? http.get(`${route(id)}/versions/${r.revision_id}`) : null
    const [now, before] = await Promise.all([open(rows[idx]),open(rows[idx+1])])
    detail.value = now
    previous.value = before
    form.value = { ...rows[idx], runtime:'none', memory:512, seconds:60,
      attachments:false, output:false, query:false, write:false }
    reason.value = ''
    dialog.value = 'detail'
  })
}
function decide(approve) {
  if (!approve && !reason.value.trim()) return ElMessage.warning('请填写驳回原因')
  const r = form.value, id = target.value
  let sandbox = null
  if (approve && id !== '@system') {
    if (r.write && !r.query) return ElMessage.warning('业务写入提案需要同时授权业务查询')
    const runtime = r.bundled ? r.runtime : 'none'
    const scripted = runtime !== 'none'
    if (scripted && (!Number.isInteger(r.memory) || !Number.isInteger(r.seconds))) {
      return ElMessage.warning('请填写脚本内存和超时限制')
    }
    sandbox = {
      python: runtime === 'python', javascript: runtime === 'javascript', network: false,
      attachments: r.attachments, output: r.output, query: r.query, write: r.write,
      memory: scripted ? r.memory : 512, seconds: scripted ? r.seconds : 60
    }
  }
  run(async () => {
    await save(`${route(id)}/${r.skill_id}/review/${r.revision_id}`, { approve, reason:reason.value, sandbox })
    if (sandbox) reviewedHere.set(r.revision_id, { tenant: id, sandbox })
  })
}
function policy(row) {
  target.value = scope.value
  form.value = { ...row, revision: row.published_revision }
  search.value = ''
  run(async () => {
    staff.value = target.value === '@system' ? [] : await http.get(`${route(target.value)}/${row.skill_id}/policy`)
    dialog.value = 'policy'
  })
}
function distribute() {
  const r = form.value
  const ids = b => staff.value.filter(x => x.allowed === b).map(x => x.id)
  run(() => save(`${route(target.value)}/${r.skill_id}/policy`, { enabled:r.enabled, revision:r.revision,
    audience: target.value === '@system' ? 'ALL' : r.audience, users:ids(true), disabled:ids(false) }))
}
async function toggle(b) {
  await ElMessageBox.confirm(`确定${b.enabled ? '停用' : '启用'} ${builtinNames[b.code]}？影响所有租户。`,'系统默认智能体')
  await run(() => save(`/skills/builtin/${b.code}?enabled=${!b.enabled}`))
}
</script>

<template>
  <main class="agents" v-loading="busy">
    <header><h2>智能体管理</h2><el-button @click="refresh">刷新</el-button></header>
    <el-tabs v-model="tab">
      <el-tab-pane label="系统默认智能体" name="system" />
      <el-tab-pane label="租户专属智能体" name="tenant" />
      <el-tab-pane :label="`审核中心（${info.pending.length}）`" name="review" />
    </el-tabs>
    <template v-if="tab === 'review'">
      <el-table :data="info.pending" empty-text="暂无待审核提交">
        <el-table-column label="归属"><template #default="{ row }">{{ owner(row.tenant) }}</template></el-table-column>
        <el-table-column prop="name" label="智能体" />
        <el-table-column label="提交人"><template #default="{ row }">{{ row.source === 'OPS' ? '平台' : row.display_name }} · {{ row.staff_code || row.submitted_by }}</template></el-table-column>
        <el-table-column label="提交时间"><template #default="{ row }">{{ date(row.submitted_at) }}</template></el-table-column>
        <el-table-column label="操作"><template #default="{ row }"><el-button link type="primary" @click="inspect(row.tenant,row)">查看并审核</el-button></template></el-table-column>
      </el-table>
    </template>
    <template v-else>
      <header>
        <el-select v-if="tab === 'tenant'" v-model="tenant" filterable placeholder="选择租户" style="width:320px">
          <el-option v-for="t in info.tenants" :key="t.id" :value="t.id" :label="`${t.name} · ${t.code}`" />
        </el-select>
        <span v-else>按任务自动组合，适用于所有租户。内置能力随经典 AI 发布。</span>
        <el-button v-if="tab === 'tenant'" :disabled="!tenant" @click="showRuns">执行记录</el-button>
        <el-button type="primary" :disabled="!scope" @click="edit()">上传 / 在线创建</el-button>
        <el-drawer v-model="auditVisible" append-to-body size="80%" :title="`${owner(tenant)} · 最近 100 次脚本执行`">
          <el-button @click="showRuns">刷新记录</el-button>
          <el-table :data="runs" empty-text="暂无执行记录">
            <el-table-column prop="name" label="智能体" />
            <el-table-column prop="employee" label="员工" />
            <el-table-column prop="staff_code" label="工号" />
            <el-table-column label="状态"><template #default="{row}">{{ states[row.state] || row.state }}</template></el-table-column>
            <el-table-column label="开始" min-width="170"><template #default="{row}">{{ date(row.started_at) }}</template></el-table-column>
            <el-table-column label="结束" min-width="170"><template #default="{row}">{{ row.finished_at ? date(row.finished_at) : '—' }}</template></el-table-column>
            <el-table-column prop="task_id" label="任务号" show-overflow-tooltip />
            <el-table-column prop="revision_id" label="审核版本" show-overflow-tooltip />
          </el-table>
        </el-drawer>
      </header>
      <template v-if="tab === 'system'">
        <header v-for="b in info.builtins" :key="b.code" class="builtin">
          <strong>{{ builtinNames[b.code] }}</strong>
          <span>{{ b.code === 'taste-skill' ? '前端开发' : '自研项目' }} · 内置 · {{ b.enabled ? '已启用' : '已停用' }}</span>
          <el-button @click="toggle(b)">{{ b.enabled ? '停用' : '启用' }}</el-button>
        </header>
      </template>
      <el-table v-if="scope" :data="latest" empty-text="暂无上传的智能体">
        <el-table-column prop="name" label="智能体" />
        <el-table-column label="最新提交"><template #default="{ row }">v{{ row.version }} · {{ status(row) }}</template></el-table-column>
        <el-table-column label="生效版本"><template #default="{ row }">{{ row.enabled ? 'v' + versions.find(x => x.revision_id === row.published_revision)?.version : '未启用' }}</template></el-table-column>
        <el-table-column label="触发 / 范围"><template #default="{ row }">{{ tab === 'system' ? triggers[versions.find(x => x.revision_id === row.published_revision)?.trigger_kind || row.trigger_kind] : row.audience === 'ALL' ? '全部员工' : '指定员工' }}</template></el-table-column>
        <el-table-column label="操作" width="245"><template #default="{ row }">
          <el-button link @click="inspect(scope,row,true)">版本记录</el-button>
          <el-button link type="primary" :disabled="row.approved == null" @click="edit(row)">更新</el-button>
          <el-button link type="primary" :disabled="!row.published_revision" @click="policy(row)">启停与授权</el-button>
        </template></el-table-column>
      </el-table>
    </template>
    <el-dialog :model-value="!!dialog" :title="owner(target) + ' · ' + ({edit:'提交版本',detail:'版本详情',policy:'启停与授权',history:'版本记录'}[dialog] || '')" width="min(960px,94vw)" :close-on-click-modal="false" @close="dialog=''">
      <div v-if="dialog === 'edit'" class="stack">
        <el-input v-model="form.name" :disabled="!!form.skill" placeholder="智能体名称" maxlength="100" />
        <el-select v-if="target === '@system'" v-model="form.trigger"><el-option v-for="k in ['frontend','project','always']" :key="k" :label="triggers[k]" :value="k" /></el-select>
        <input type="file" accept=".md,.zip" @change="loadFile" />
        <span>{{ form.filename }} · SKILL.md 不超过 128 KiB，ZIP 不超过 700 KiB。附带脚本仅供审核，不执行。</span>
        <el-alert v-if="form.replaceZip && !form.archive" title="原版本包含附件，更新请上传完整 ZIP。" :closable="false" />
        <el-input v-if="!form.archive" v-model="form.text" type="textarea" :rows="14" placeholder="填写用途、使用说明、所需权限和完整指令" />
        <el-button type="primary" :disabled="busy || !form.name.trim() || (!form.archive && (form.replaceZip || !form.text.trim()))" @click="run(() => save(`${route(target)}/versions`, {skill:form.skill,name:form.name,trigger:form.trigger,text:form.text,archive:form.archive}))">提交审核</el-button>
      </div>
      <el-table v-if="dialog === 'history'" :data="history">
        <el-table-column label="版本"><template #default="{ row }">v{{ row.version }} · {{ status(row) }}</template></el-table-column>
        <el-table-column label="提交时间"><template #default="{ row }">{{ date(row.submitted_at) }}</template></el-table-column>
        <el-table-column label="已审批权限" min-width="200"><template #default="{ row }">{{ approvalSummary(row) }}</template></el-table-column>
        <el-table-column prop="reason" label="审核意见" />
        <el-table-column label="操作"><template #default="{ row }"><el-button link type="primary" @click="inspect(target,row)">查看详情</el-button></template></el-table-column>
      </el-table>
      <div v-if="dialog === 'detail'" class="stack">
        <strong>{{ form.name }} · v{{ form.version }} · {{ status(form) }} · {{ triggers[form.trigger_kind] }}</strong>
        <span>{{ form.display_name || form.submitted_by }} {{ form.staff_code }} · {{ form.department || form.source }} · {{ date(form.submitted_at) }}</span>
        <span v-if="form.approved === true">已审批权限：{{ approvalSummary(form) }}</span>
        <span>请核对用途、使用说明、所需权限和全部文件。此处只展示文件内容，不执行脚本。</span>
        <details v-for="f in changes" :key="f.path" :open="f.path === 'SKILL.md'">
          <summary>{{ f.path }} · {{ f.change }}</summary>
          <div class="compare"><div v-if="previous">上一版<pre>{{ f.old ?? '无此文件' }}</pre></div><div>本次提交<pre>{{ f.current ?? '已删除' }}</pre></div></div>
        </details>
        <template v-if="form.approved == null">
          <el-alert :closable="false" :title="form.published_revision ? '通过后将替换原版本，仅沿用启停状态及发布范围。版本权限需重新勾选。' : '首次通过后仍需在启停与授权中开放。'" />
          <span v-if="published">已发布版本 v{{ published.version }} 的已审批权限：{{ approvalSummary(published) }}</span>
          <template v-if="target !== '@system'">
            <fieldset class="stack" :disabled="busy">
              <legend>本版本授权</legend>
              <span>默认不授予任何权限。纯指令也可单独授权，不需要启用脚本。</span>
              <div>
                <el-checkbox v-model="form.attachments">读取本次任务附件</el-checkbox>
                <el-checkbox v-model="form.output">生成成果文件</el-checkbox>
              </div>
              <div>
                <el-checkbox v-model="form.query" @change="allowed => { if (!allowed) form.write = false }">业务查询</el-checkbox>
                <el-checkbox v-model="form.write" :disabled="!form.query">业务写入提案</el-checkbox>
              </div>
              <span>写入需先授权查询。员工核对变更前后内容并确认后才会写入。取消查询将同时取消写入授权。</span>
            </fieldset>
            <fieldset v-if="form.bundled" class="stack" :disabled="busy">
              <legend>脚本执行</legend>
              <el-radio-group v-model="form.runtime">
                <el-radio value="none" label="none">不运行脚本</el-radio>
                <el-radio value="python" label="python" :disabled="!detail.files.some(f => f.path === 'scripts/main.py')">Python · scripts/main.py</el-radio>
                <el-radio value="javascript" label="javascript" :disabled="!detail.files.some(f => f.path === 'scripts/main.js')">JavaScript · scripts/main.js</el-radio>
              </el-radio-group>
              <template v-if="form.runtime !== 'none'">
                <span>仅在员工主动选择时运行。1 核 CPU，临时空间 500 MB，禁止联网和直接访问业务数据。</span>
                <label>内存 MB <el-input-number v-model="form.memory" :min="128" :max="512" :precision="0" /></label>
                <label>超时 秒 <el-input-number v-model="form.seconds" :min="1" :max="60" :precision="0" /></label>
                <small>修改脚本需重新审核，未配置隔离环境时拒绝执行。</small>
              </template>
            </fieldset>
          </template>
          <span v-else>系统默认智能体不能运行脚本、读取员工附件、生成成果文件或访问业务数据。</span>
          <el-input v-model="reason" type="textarea" maxlength="1000" placeholder="审核意见，驳回时必填" />
          <div><el-button :disabled="busy" @click="decide(false)">驳回</el-button><el-button type="primary" :disabled="busy" @click="decide(true)">审核通过</el-button></div>
        </template>
        <span v-else>{{ form.reviewer }} · {{ date(form.reviewed_at) }} · {{ form.reason }}</span>
      </div>
      <div v-if="dialog === 'policy'" class="stack">
        <strong>{{ form.name }} · 当前审核通过版本</strong>
        <span v-if="published">v{{ published.version }} 已审批权限：{{ approvalSummary(published) }}</span>
        <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" />
        <template v-if="target !== '@system'">
          <el-radio-group v-model="form.audience">
            <el-radio value="ALL" label="ALL">全部员工</el-radio><el-radio value="SELECTED" label="SELECTED">指定员工</el-radio>
          </el-radio-group>
          <span>仅已开通 AI 的员工可用。全部员工包含以后开通 AI 的员工，单人关闭优先。</span>
          <el-input v-model="search" clearable placeholder="搜索姓名或工号" />
          <el-table :data="visibleStaff" max-height="360" row-key="id">
            <el-table-column prop="name" label="姓名" /><el-table-column prop="code" label="工号" />
            <el-table-column label="单人授权" width="300"><template #default="{ row }">
              <el-button size="small" :type="row.allowed == null ? 'primary' : 'default'" @click="row.allowed=null">跟随范围</el-button>
              <el-button size="small" :disabled="form.audience === 'ALL'" :type="row.allowed === true ? 'primary' : 'default'" @click="row.allowed=true">指定开放</el-button>
              <el-button size="small" :type="row.allowed === false ? 'danger' : 'default'" @click="row.allowed=false">单人关闭</el-button>
            </template></el-table-column>
          </el-table>
        </template>
        <span v-else>启用后按触发条件自动应用于所有租户。</span>
        <el-button type="primary" :disabled="busy" @click="distribute">保存启停与授权</el-button>
      </div>
    </el-dialog>
  </main>
</template>

<style scoped>
.agents { padding: 18px; background: white; color: #25364a; }
header { display:flex; align-items:center; justify-content:space-between; gap:16px; margin-bottom:16px }
h2 { font-size:18px; margin:0 }
.builtin { background:#f4f8fb; padding:12px; border-radius:6px }
.stack { display:grid; grid-template-columns:minmax(0,1fr); gap:14px }
summary { cursor:pointer; color:#167caa; overflow-wrap:anywhere }
.compare { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,320px),1fr)); gap:12px; margin-top:10px }
pre { white-space:pre-wrap; overflow-wrap:anywhere; max-height:340px; overflow:auto; background:#f5f7fa; padding:12px }
</style>
