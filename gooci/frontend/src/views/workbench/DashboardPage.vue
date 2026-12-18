<template>
  <div>
    <section class="panel" aria-label="工作台工具">
      <header>
        <h2>我的工具</h2>
        <el-button plain :disabled="loading || !!busy" @click="load">刷新</el-button>
        <el-button v-if="session.profile?.roleName === '企业管理员'" type="primary" plain @click="router.push({name:'appAuth'})">配置授权</el-button>
      </header>
      <el-skeleton v-if="loading" :rows="4" />
      <p v-else-if="error" role="alert">{{ error }} <el-button link type="primary" @click="load">重新加载</el-button></p>
      <p v-else-if="!groups.length">暂无可用工具，请联系企业管理员确认授权。</p>
      <section v-for="group in groups" v-else :key="group.label" class="group">
        <h3>{{ group.label }}</h3>
        <ul>
          <li v-for="app in group.apps" :key="app.id">
            <button class="home-app" type="button" :disabled="!!busy" @click="openApp(app)">
              <AppMark :code="app.appCode" :name="app.appName" size="sm" />
              <span>{{ app.appName }}</span>
            </button>
            <template v-if="app.personal">
              <span v-if="app.review" class="state">{{ reviewText[app.review.status] }}</span>
              <p v-if="app.review?.status === 'REJECTED' && app.review.reason">原因：{{ app.review.reason }}</p>
              <el-button v-if="!app.review || app.review.status === 'REJECTED'" size="small" type="primary" plain
                         :disabled="!!busy" :loading="busy === 'push:' + app.id" @click="push(app)">
                {{ app.review ? '重新推送' : '推送给企业' }}
              </el-button>
            </template>
          </li>
        </ul>
      </section>
    </section>
    <section class="panel">
      <h2>待办任务</h2>
      <p v-if="todoError" role="alert">待办加载失败。<el-button link type="primary" @click="loadTodos">重试</el-button></p>
      <el-table v-else v-loading="todoLoading" :data="todos" empty-text="暂无待办任务">
        <el-table-column prop="bizLine" label="业务线" />
        <el-table-column prop="taskType" label="类型" />
        <el-table-column prop="content" label="内容" />
        <el-table-column prop="senderName" label="发送者" />
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <button v-if="row.handlePath" class="org-link" type="button" @click="handleTodo(row)">处理</button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../../api/http'
import { AI_CODES, openTodoHandle, openWorkbenchApp } from '../../api/moduleLaunch'
import { useSessionStore } from '../../stores/session'
import AppMark from '../../components/AppMark.vue'
import { homeGroups, reviewText } from './toolModel.mjs'

const router = useRouter(), session = useSessionStore()
const loading = ref(true), busy = ref(''), error = ref(''), groups = ref([])
const todoLoading = ref(true), todoError = ref(false), todos = ref([])
let request = 0
async function load() {
  const current = ++request
  error.value = ''
  loading.value = true
  groups.value = []
  try {
    const [tools, board, mine] = await Promise.all([
      http.get('/console/tools'), http.get('/console/biz/apps'), http.get('/console/tools/mine')
    ])
    if (request === current) groups.value = homeGroups(tools, board.apps, mine, AI_CODES)
  } catch {
    if (request === current) error.value = '暂时无法获取工具和审核状态，请检查登录后重试。'
  } finally { if (request === current) loading.value = false }
}
async function push(app) {
  if (busy.value) return
  busy.value = `push:${app.id}`
  try {
    await ElMessageBox.confirm('通过后将转为企业工具，默认全员可用，不再保留个人副本。驳回后可以修改并重新推送。', `推送“${app.appName}”`, { confirmButtonText:'确认推送', cancelButtonText:'取消' })
    await http.post(`/console/tools/${encodeURIComponent(app.id)}/push`)
    ElMessage.success('已推送，等待企业管理员审核')
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error('推送未确认，请核对最新审核状态')
      await load()
    }
  } finally { busy.value = '' }
}
async function verify(code) {
  const tool = await http.get(`/console/tools/${encodeURIComponent(code)}/open`)
  if (!tool?.online || tool.appCode !== code) throw new Error('不可用')
  return tool
}
async function openApp(app) {
  if (busy.value) return
  busy.value = app.id
  try {
    const tool = await verify(app.appCode)
    if (tool.id !== app.id || tool.revision !== app.revision || tool.personal !== app.personal) {
      ElMessage.info('工具版本或归属已变更，请刷新后重新打开')
      return await load()
    }
    const isAi = AI_CODES.has(app.appCode)
    const opened = await openWorkbenchApp(isAi ? { ...app, publicUrl: '' } : app)
    // AI 交接失败时由启动页提供对应版本的提示，避免再提示一次通用错误。
    if (!opened && !isAi) ElMessage.warning('未能打开工具，请检查入口配置')
  } catch { ElMessage.error('工具当前不可用，请刷新确认授权') }
  finally { busy.value = '' }
}
async function handleTodo(row) {
  try {
    if (row.appCode) await verify(row.appCode)
    await openTodoHandle(row, path => router.push(path))
  } catch { ElMessage.error('无法处理该待办，请确认工具权限') }
}
async function loadTodos() {
  todoLoading.value = true
  todoError.value = false
  try { todos.value = (await http.get('/console/todo', { params:{ pageNo:1,pageSize:10 } })).records }
  catch { todoError.value = true }
  finally { todoLoading.value = false }
}
function refresh() { if (!loading.value && !busy.value) load() }
onMounted(() => { load(); loadTodos(); window.addEventListener('focus', refresh) })
onUnmounted(() => window.removeEventListener('focus', refresh))
</script>

<style scoped>
.panel { background:#fff; border-radius:8px; padding:16px 18px; margin-bottom:16px }
header { display:flex; align-items:center; flex-wrap:wrap; gap:8px }
header .el-button { margin:0 }
h2,h3 { font-weight:600; margin:0; font-size:16px }
h2 { margin-right:auto }
h3 { font-size:15px; color:#145860; margin:16px 0 10px }
.group+.group { border-top:1px solid #d5e4ec }
ul { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(144px,100%),1fr)); gap:16px; padding:0; list-style:none }
li,.home-app { display:flex; flex-direction:column; align-items:center; gap:8px; text-align:center; overflow-wrap:anywhere; min-width:0 }
.home-app { border:0; cursor:pointer; background:transparent; color:var(--gooci-text); width:100%; padding:10px; border-radius:6px; font-size:14px }
.home-app:hover,.home-app:focus-visible { background:var(--gooci-soft); color:var(--gooci-primary-dark) }
.state,p { color:#405872; line-height:1.6; font-size:14px }
li p { margin:0; text-align:left }
</style>
