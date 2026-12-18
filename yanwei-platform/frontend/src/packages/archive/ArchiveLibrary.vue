<template>
  <section class="ar-page">
    <div class="ar-hd">
      <h1>图档库</h1>
      <div class="sp">
        <button class="ar-btn" @click="toast('导出任务已提交')">导出清单</button>
        <button class="ar-btn" @click="toggleView">{{ cards ? '列表' : '缩略图' }}</button>
        <button class="ar-btn" @click="reload">刷新</button>
        <button class="ar-btn" @click="uploadOn = true">新增图档</button>
        <button class="ar-btn primary" @click="goPrint()">批量打印</button>
      </div>
    </div>

    <div class="ar-filter">
      <input class="ar-w220" v-model="kw" placeholder="图号 / 名称 / 材质" @input="reload">
      <select v-model="customer" @change="reload">
        <option>全部客户</option>
        <option>哈汽</option>
        <option>东汽</option>
        <option>上汽</option>
        <option>国标</option>
        <option>测绘</option>
        <option>其他</option>
      </select>
      <select v-model="category" @change="reload">
        <option>全部类别</option>
        <option>产品图纸</option>
        <option>图纸附表</option>
        <option>工艺文件</option>
      </select>
      <select v-model="secret" @change="reload">
        <option>全部密级</option>
        <option>公开</option>
        <option>内部</option>
        <option>受控</option>
        <option>涉密</option>
      </select>
      <select v-model="status" @change="reload">
        <option>受控</option>
        <option>全部版本</option>
        <option>临时</option>
        <option>作废</option>
      </select>
      <button class="ar-btn primary" @click="reload">检索</button>
      <button class="ar-btn" @click="adv = !adv">高级筛选</button>
      <button class="ar-btn" @click="reset">重置</button>
    </div>
    <div v-if="adv" class="ar-filter">
      <input placeholder="规格" v-model="specKw" @input="reload">
      <input placeholder="材质" v-model="matKw" @input="reload">
    </div>

    <div class="ar-body">
      <div class="ar-card ar-tree">
        <div class="cap">客户 → 类别</div>
        <TreeNodes :nodes="tree.nodes" :on="treeCode" @pick="pickTree" />
        <div class="ar-hr"></div>
        <div class="cap">快捷视图</div>
        <div
          v-for="q in tree.quick"
          :key="q.code"
          class="ar-tn"
          :class="{ on: quick === q.code }"
          @click="pickQuick(q.code)"
        >
          {{ q.name }} <span class="c">{{ q.qty }}</span>
        </div>
      </div>

      <div class="ar-main">
        <div v-if="picked.length" class="ar-batch">
          <span class="tag t-blue">已选 {{ picked.length }} 项</span>
          <button class="ar-btn" @click="toast('批量挂接面板已打开')">批量挂接</button>
          <button class="ar-btn" @click="toast('已发起下载审批，通过后链接有效期24小时')">批量下载</button>
          <button class="ar-btn primary" @click="goPrint(picked)">批量打印</button>
          <button class="ar-btn" @click="picked = []">取消选择</button>
        </div>

        <div v-if="!cards" class="ar-tbl">
          <table>
            <thead>
              <tr>
                <th style="width:34px"><input type="checkbox" :checked="allOn" @change="toggleAll"></th>
                <th style="width:52px">缩略图</th>
                <th>图号</th>
                <th>名称</th>
                <th>规格</th>
                <th>材质</th>
                <th>版本</th>
                <th>状态</th>
                <th>密级</th>
                <th>关联订单</th>
                <th>最近打印</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in pageRows" :key="row.id">
                <td><input type="checkbox" :checked="picked.includes(row.id)" @change="toggle(row.id)"></td>
                <td><div class="thumb">图</div></td>
                <td class="ar-mono ar-link" @click="openDoc(row)">{{ row.dwgNo }}</td>
                <td>{{ row.name }}</td>
                <td>{{ row.spec }}</td>
                <td class="ar-mono">{{ row.material }}</td>
                <td>{{ row.version }}</td>
                <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
                <td><span class="tag" :class="secClass(row.secret)">{{ row.secret }}</span></td>
                <td>{{ row.orderCount }}</td>
                <td class="muted">{{ row.lastPrintAt || '—' }}</td>
                <td>
                  <div class="ar-ops">
                    <span class="ar-link" @click="openDoc(row)">预览</span>
                    <span class="ar-link" @click="goFill(row)">填参</span>
                    <span class="ar-link" @click="goPrint([row.id])">打印</span>
                    <span class="ar-link" @click="openDoc(row)">详情</span>
                  </div>
                </td>
              </tr>
              <tr v-if="!shown.length">
                <td colspan="12" class="empty">未找到匹配的图档</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-else class="ar-tbl" style="padding:12px">
          <div class="cards">
            <div v-for="row in pageRows" :key="row.id" class="card-item" @click="openDoc(row)">
              <div class="big">{{ row.dwgNo }}</div>
              <div>{{ row.name }}</div>
              <div class="muted">{{ row.spec }} · {{ row.material }}</div>
            </div>
          </div>
        </div>

        <div class="ar-foot">
          <span>共 {{ shown.length }} 条 · 已选 {{ picked.length }} 条</span>
          <span>第 {{ page }} / {{ pages }} 页</span>
          <span class="r">
            每页
            <select v-model.number="size">
              <option :value="20">20</option>
              <option :value="50">50</option>
              <option :value="100">100</option>
            </select>
          </span>
        </div>
      </div>
    </div>

    <DocDrawer v-if="current" :doc="current" @close="current = null" @print="goPrint([current.id])" @voided="onVoid" @upload="uploadOn = true" @fill="goFill(current)" />
    <UploadModal v-if="uploadOn" @close="uploadOn = false" @ok="onCreated" />
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { archiveApi } from './api'
import { toast } from '../../shell/ui/notice'
import DocDrawer from './DocDrawer.vue'
import UploadModal from './UploadModal.vue'
import TreeNodes from './TreeNodes.vue'

const router = useRouter()
const rows = ref([])
const tree = ref({ nodes: [], quick: [] })
const kw = ref('')
const customer = ref('全部客户')
const category = ref('全部类别')
const secret = ref('全部密级')
const status = ref('受控')
const specKw = ref('')
const matKw = ref('')
const treeCode = ref('all')
const quick = ref('')
const adv = ref(false)
const cards = ref(false)
const picked = ref([])
const current = ref(null)
const uploadOn = ref(false)
const page = ref(1)
const size = ref(20)

const shown = computed(() => rows.value.filter((row) => {
  if (specKw.value && !(row.spec || '').includes(specKw.value)) return false
  if (matKw.value && !(row.material || '').includes(matKw.value)) return false
  return true
}))
const pages = computed(() => Math.max(1, Math.ceil(shown.value.length / size.value)))
const pageRows = computed(() => {
  const start = (page.value - 1) * size.value
  return shown.value.slice(start, start + size.value)
})
const allOn = computed(() => pageRows.value.length > 0 && pageRows.value.every((row) => picked.value.includes(row.id)))

function stClass(s) {
  return s === '受控' ? 't-blue' : s === '临时' ? 't-orange' : 't-gray'
}
function secClass(s) {
  return s === '涉密' ? 't-red' : s === '受控' ? 't-orange' : 't-gray'
}

async function reload() {
  try {
    tree.value = await archiveApi.tree()
    rows.value = await archiveApi.docs({
      kw: kw.value,
      customer: customer.value,
      category: category.value,
      secret: secret.value,
      status: status.value,
      tree: treeCode.value,
      quick: quick.value
    })
    page.value = 1
    picked.value = picked.value.filter((id) => rows.value.some((row) => row.id === id))
  } catch (e) {
    toast(e.message || '图档接口不可用', 'warn')
  }
}

function reset() {
  kw.value = ''
  customer.value = '全部客户'
  category.value = '全部类别'
  secret.value = '全部密级'
  status.value = '受控'
  specKw.value = ''
  matKw.value = ''
  treeCode.value = 'all'
  quick.value = ''
  reload()
}

function pickTree(code) {
  treeCode.value = code
  quick.value = ''
  reload()
}
function pickQuick(code) {
  quick.value = code === quick.value ? '' : code
  reload()
}
function toggle(id) {
  picked.value = picked.value.includes(id)
    ? picked.value.filter((x) => x !== id)
    : [...picked.value, id]
}
function toggleAll(e) {
  const ids = pageRows.value.map((row) => row.id)
  if (e.target.checked) picked.value = [...new Set([...picked.value, ...ids])]
  else picked.value = picked.value.filter((id) => !ids.includes(id))
}
function toggleView() {
  cards.value = !cards.value
  toast(cards.value ? '已切换为缩略图' : '已切换为列表')
}
function openDoc(row) {
  current.value = row
}
async function goPrint(ids) {
  const docIds = ids && ids.length ? ids : picked.value
  if (docIds.length) await archiveApi.printAdd(docIds)
  router.push('/print')
}
function goFill(row) {
  router.push({ path: '/draw-fill', query: { doc: String(row.id) } })
}
async function onVoid() {
  if (!current.value) return
  await archiveApi.voidDoc(current.value.id)
  toast('已作废，打印入口关闭', 'warn')
  current.value = null
  reload()
}
function onCreated() {
  uploadOn.value = false
  toast('图档已入库，失败项进入待挂接')
  reload()
}

onMounted(reload)
</script>
