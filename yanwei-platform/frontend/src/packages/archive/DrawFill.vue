<template>
  <section class="ar-page">
    <div class="ar-hd">
      <h1>图纸填参</h1>
      <span class="muted">从图文档选图 · 未生成的可出首版 · 已有的可补传新版</span>
      <div class="sp">
        <button class="ar-btn" :disabled="!doc || hasFill" @click="pickFile">生成首版</button>
        <button class="ar-btn" :disabled="!doc || !hasFill" @click="pickFile">补传新版</button>
        <button class="ar-btn" :disabled="!tpl" @click="runOcr">抽字母</button>
        <button class="ar-btn" :class="{ primary: pinOn }" :disabled="!tpl" @click="pinOn = !pinOn">
          {{ pinOn ? '挂点中' : '点图挂点' }}
        </button>
        <button class="ar-btn" :disabled="!tpl" @click="saveTpl">保存本版</button>
        <button class="ar-btn" :disabled="!tpl" @click="confirmTpl">确认本版</button>
        <button class="ar-btn primary" :disabled="!tpl || !spec" @click="print">预览打印</button>
      </div>
    </div>

    <div class="ar-body">
      <div class="ar-card ar-tree">
        <div class="cap">客户 → 类别</div>
        <label class="ar-search">
          <svg viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="7" cy="7" r="4.2" fill="none" stroke="currentColor" stroke-width="1.4"/>
            <path d="M10.2 10.2L13.5 13.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/>
          </svg>
          <input v-model="kw" placeholder="图号 / 名称 / 材质 / 规格" @input="onKw">
        </label>
        <TreeNodes :nodes="tree.nodes" :on="treeCode" @pick="pickTree" />
        <div class="ar-hr"></div>
        <div class="cap">填参</div>
        <div class="ar-tn" :class="{ on: fillFilter === '' }" @click="fillFilter = ''">全部 <span class="c">{{ docs.length }}</span></div>
        <div class="ar-tn" :class="{ on: fillFilter === '未生成' }" @click="fillFilter = '未生成'">未生成 <span class="c">{{ countOf('未生成') }}</span></div>
        <div class="ar-tn" :class="{ on: fillFilter === '已有' }" @click="fillFilter = '已有'">已有填参 <span class="c">{{ docs.length - countOf('未生成') }}</span></div>
      </div>

      <div class="fill-work">
        <div class="ar-tbl fill-docs">
          <table>
            <thead>
              <tr>
                <th>图号</th>
                <th>名称</th>
                <th>客户</th>
                <th>类别</th>
                <th>填参</th>
                <th>版次</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in shown"
                :key="row.id"
                :class="{ on: docId === row.id }"
                @click="pickDoc(row)"
              >
                <td class="ar-mono">{{ row.dwgNo }}</td>
                <td>{{ row.name }}</td>
                <td>{{ row.customer }}</td>
                <td>{{ row.category }}</td>
                <td><span class="tag" :class="stClass(row.fillStatus)">{{ row.fillStatus }}</span></td>
                <td>{{ row.verCount ? `第 ${row.verNo} 版 / ${row.verCount}` : '—' }}</td>
              </tr>
              <tr v-if="!shown.length">
                <td colspan="6" class="empty">{{ kw.trim() ? '未找到匹配的图纸' : '该分类下没有图纸' }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="fill-pane" :class="{ cover: paneTop < 24 }" :style="{ top: paneTop + 'px' }">
        <div
          class="fill-pull"
          title="上拉展开图纸，挡住图纸列表"
          @mousedown.prevent="pullStart"
        >
          <span>{{ paneTop < 24 ? '显示图纸列表' : '上拉展开图纸' }}</span>
        </div>
        <div class="kvbar" style="margin:0">
          <div><label>图号</label><b class="ar-mono">{{ doc?.dwgNo || '—' }}</b></div>
          <div><label>名称</label><b>{{ doc?.name || '—' }}</b></div>
          <div>
            <label>填参版</label>
            <select v-if="tpls.length" v-model="tplId" style="height:30px;min-width:120px">
              <option v-for="row in tpls" :key="row.id" :value="row.id">
                第 {{ row.verNo }} 版{{ row.current ? ' · 当前' : '' }}
              </option>
            </select>
            <b v-else>—</b>
          </div>
          <div><label>材质</label><b>{{ tpl?.material || doc?.material || '—' }}</b></div>
          <div><label>标准</label><b>{{ tpl?.standard || doc?.standard || '—' }}</b></div>
          <div>
            <label>状态</label>
            <b><span class="tag" :class="stClass(tpl?.status || doc?.fillStatus)">{{ tpl?.status || doc?.fillStatus || '—' }}</span></b>
          </div>
        </div>

        <div class="fill-grid">
          <div class="ar-panel ar-card">
            <div class="ar-phd"><h3>规格</h3></div>
            <div class="ar-pbd">
              <div class="muted" style="margin-bottom:8px">点规格，字母旁叠上这一行的尺寸</div>
              <div
                v-for="row in tpl?.specs || []"
                :key="row.spec"
                class="spec-chip"
                :class="{ on: spec?.spec === row.spec }"
                @click="specKey = row.spec"
              >
                {{ row.spec }}<span v-if="row.qty" class="muted"> · {{ row.qty }} 件</span>
              </div>
              <div v-if="!tpl" class="muted">左侧选一张图。没有填参就生成首版，已有的可补传新版。</div>
              <div v-else-if="!(tpl?.specs || []).length" class="muted">还没有规格行，右侧可贴对照表</div>
              <div class="ar-hr"></div>
              <div class="muted">本档数量</div>
              <div style="margin-top:4px">{{ spec ? `${spec.spec} × ${spec.qty || 0} 件` : '—' }}</div>
            </div>
          </div>

          <div class="ar-panel ar-card">
            <div class="ar-phd">
              <h3>原图</h3>
              <div class="sp">
                <label class="check" style="margin:0"><input type="checkbox" v-model="showDots"> 显示挂点</label>
              </div>
            </div>
            <div class="ar-pbd fill-stage" @mousemove="onMove" @mouseup="drag = -1">
              <div v-if="!src" class="empty">{{ doc ? (hasFill ? '本版没有页图' : '这张图还没有填参，点「生成首版」传文件') : '从图文档分类里选一张图纸' }}</div>
              <div v-else ref="sheet" class="fill-sheet" @click="onSheet">
                <img :src="src" alt="">
                <div
                  v-for="(a, i) in visibleVals"
                  :key="'v' + i + a.code"
                  class="fill-val"
                  :style="valueStyle(a)"
                >{{ a.text }}</div>
                <div
                  v-for="(a, i) in (tpl?.anchors || [])"
                  v-show="pinOn || showDots"
                  :key="'d' + i + a.code"
                  class="fill-dot"
                  :style="handleStyle(a)"
                  @mousedown.stop.prevent="drag = i"
                  @dblclick.stop.prevent="flipAxis(a)"
                ><b>{{ labelOf(a.code) }}</b></div>
              </div>
              <div class="fill-table" v-if="tpl">
                <table>
                  <thead>
                    <tr>
                      <th>规格</th>
                      <th v-for="col in tpl.cols" :key="col">{{ labelOf(col) }}</th>
                      <th>数量</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="row in tpl.specs"
                      :key="row.spec"
                      :class="{ on: spec?.spec === row.spec }"
                      @click="specKey = row.spec"
                    >
                      <td>{{ row.spec }}</td>
                      <td v-for="col in tpl.cols" :key="col">{{ row.values?.[col] ?? '—' }}</td>
                      <td>{{ row.qty || 0 }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          <div class="ar-panel ar-card">
            <div class="ar-phd"><h3>参数核对</h3></div>
            <div class="ar-pbd">
              <div class="ar-fld">
                <label>标记</label>
                <input :value="mark" readonly>
              </div>
              <div class="ar-fld" v-for="col in (tpl?.cols || [])" :key="col">
                <label>{{ labelOf(col) }}</label>
                <input :value="spec?.values?.[col] || ''" :readonly="!spec" @change="setVal(col, $event.target.value)">
              </div>
              <label class="check"><input type="checkbox" v-model="checked"> 已对照总图尺寸表</label>
              <div class="ar-hr"></div>
              <div class="ar-fld">
                <label>挂点字母</label>
                <select v-model="pinCode">
                  <option value="">按缺的字母补</option>
                  <option v-for="col in (tpl?.cols || [])" :key="col" :value="col">{{ labelOf(col) }}</option>
                </select>
              </div>
              <button class="ar-btn" style="width:100%;margin-bottom:8px" @click="pasteOn = !pasteOn">粘贴规格对照表</button>
              <textarea
                v-if="pasteOn"
                v-model="pasteText"
                rows="8"
                placeholder="规格,d1,d2,...,L,数量"
                style="width:100%;font-size:12px;border:1px solid #d8d4c8;padding:8px"
              ></textarea>
              <button v-if="pasteOn" class="ar-btn primary" style="width:100%;margin-top:8px" @click="applyPaste">读入对照表</button>
            </div>
          </div>
        </div>
        </div>
      </div>
    </div>
    <input ref="fileEl" type="file" accept=".doc,.docx,.pdf,.rtf,.wmf,image/png,image/jpeg,image/webp,.png,.jpg,.jpeg,.webp" hidden @change="onFile">
  </section>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { archiveApi } from './api'
import TreeNodes from './TreeNodes.vue'
import {
  handleStyle,
  imageSrc,
  labelOf,
  ocrPayload,
  parseSpecTable,
  pctOfEvent,
  valueStyle
} from './fillGeom'
import { printFill } from './fillPrint'
import { toast } from '../../shell/ui/notice'

const route = useRoute()
const router = useRouter()
const tree = ref({ nodes: [] })
const treeCode = ref('all')
const fillFilter = ref('')
const kw = ref('')
const docs = ref([])
const docId = ref(null)
const tpls = ref([])
const tplId = ref(null)
const specKey = ref('')
const pinOn = ref(false)
const showDots = ref(false)
const pinCode = ref('')
const drag = ref(-1)
const checked = ref(false)
const pasteOn = ref(false)
const pasteText = ref('')
const sheet = ref(null)
const fileEl = ref(null)
const PANE_DOWN = 176
const paneTop = ref(PANE_DOWN)
const pulling = ref(false)
let pullY = 0
let pullStartTop = PANE_DOWN
let pullMoved = false

function pullStart(ev) {
  if (ev.button !== 0) return
  pulling.value = true
  pullMoved = false
  pullY = ev.clientY
  pullStartTop = paneTop.value
  window.addEventListener('mousemove', pullMove)
  window.addEventListener('mouseup', pullEnd)
}

function pullMove(ev) {
  if (!pulling.value) return
  const dy = ev.clientY - pullY
  if (Math.abs(dy) > 4) pullMoved = true
  paneTop.value = Math.max(0, Math.min(PANE_DOWN, pullStartTop + dy))
}

function pullEnd() {
  window.removeEventListener('mousemove', pullMove)
  window.removeEventListener('mouseup', pullEnd)
  pulling.value = false
  if (!pullMoved) {
    paneTop.value = paneTop.value > 0 ? 0 : PANE_DOWN
    return
  }
  paneTop.value = paneTop.value < PANE_DOWN / 2 ? 0 : PANE_DOWN
}

onUnmounted(() => {
  window.removeEventListener('mousemove', pullMove)
  window.removeEventListener('mouseup', pullEnd)
})

const shown = computed(() => docs.value.filter((row) => {
  if (fillFilter.value === '未生成' && row.fillStatus !== '未生成') return false
  if (fillFilter.value === '已有' && row.fillStatus === '未生成') return false
  const q = kw.value.trim().toLowerCase()
  if (!q) return true
  const blob = [row.dwgNo, row.name, row.spec, row.material, row.customer, row.category].join(' ').toLowerCase()
  return blob.includes(q)
}))
const doc = computed(() => docs.value.find((row) => row.id === docId.value) || null)
const hasFill = computed(() => (doc.value?.verCount || 0) > 0)
const tpl = computed(() => tpls.value.find((row) => String(row.id) === String(tplId.value)) || tpls.value.find((row) => row.current) || tpls.value[0] || null)
const spec = computed(() => (tpl.value?.specs || []).find((row) => row.spec === specKey.value) || tpl.value?.specs?.[0] || null)
const src = computed(() => imageSrc(tpl.value))
const mark = computed(() => {
  if (!tpl.value) return ''
  return `${tpl.value.name || '零件'} ${spec.value?.spec || ''} / ${tpl.value.dwgNo || ''}`
})
const visibleVals = computed(() => {
  const values = spec.value?.values || {}
  return (tpl.value?.anchors || []).flatMap((a) => {
    const text = values[a.code]
    if (text == null || text === '' || text === '—') return []
    return [{ ...a, text }]
  })
})

function stClass(status) {
  if (status === '已复核') return 't-green'
  if (status === '待复核') return 't-orange'
  if (status === '未生成') return 't-gray'
  return 't-gray'
}

function countOf(status) {
  return docs.value.filter((row) => row.fillStatus === status).length
}

function pickSpec(row) {
  const list = row?.specs || []
  const hit = list.find((s) => s.qty > 0) || list[0]
  specKey.value = hit?.spec || ''
}

async function loadTree() {
  try {
    tree.value = await archiveApi.tree()
  } catch (e) {
    toast(e.message || '图档分类加载失败', 'warn')
  }
}

async function loadDocs() {
  try {
    docs.value = await archiveApi.fillDocs({ tree: treeCode.value })
  } catch (e) {
    toast(e.message || '图档列表加载失败', 'warn')
  }
}

async function loadTpls(id) {
  if (!id) {
    tpls.value = []
    tplId.value = null
    return
  }
  tpls.value = await archiveApi.fillTpls({ docId: id })
  const cur = tpls.value.find((row) => row.current) || tpls.value[tpls.value.length - 1]
  tplId.value = cur?.id || null
  pickSpec(tpl.value)
}

async function pickDoc(row) {
  docId.value = row.id
  router.replace({ query: { ...route.query, doc: String(row.id) } })
  await loadTpls(row.id)
  showDots.value = false
  pinOn.value = false
  checked.value = false
}

function pickTree(code) {
  treeCode.value = code
  loadDocs()
}

function onKw() {
  paneTop.value = PANE_DOWN
}

function setVal(code, value) {
  if (!spec.value) return
  spec.value.values = { ...(spec.value.values || {}), [code]: value }
}

function flipAxis(a) {
  a.axis = a.axis === 'v' ? 'h' : 'v'
}

function onMove(ev) {
  if (drag.value < 0 || !sheet.value || !tpl.value) return
  const p = pctOfEvent(ev, sheet.value)
  const a = tpl.value.anchors[drag.value]
  if (!a) return
  a.nx = p.nx
  a.ny = p.ny
}

function unused() {
  const used = new Set((tpl.value?.anchors || []).map((a) => a.code))
  return (tpl.value?.cols || []).find((c) => !used.has(c)) || pinCode.value || 'd1'
}

function onSheet(ev) {
  if (!pinOn.value || !tpl.value || !sheet.value) return
  if (ev.target.closest('.fill-dot')) return
  const p = pctOfEvent(ev, sheet.value)
  if (!tpl.value.anchors) tpl.value.anchors = []
  tpl.value.anchors.push({
    code: pinCode.value || unused(),
    nx: p.nx,
    ny: p.ny,
    axis: 'h',
    source: 'hand'
  })
}

function pickFile() {
  if (!docId.value) {
    toast('先选图文档里的图纸', 'warn')
    return
  }
  fileEl.value?.click()
}

async function onFile(ev) {
  const file = ev.target.files?.[0]
  ev.target.value = ''
  if (!file || !docId.value) return
  try {
    toast(hasFill.value ? '正在补传新版' : '正在生成首版')
    const created = await archiveApi.fillIngest(file, docId.value)
    await loadDocs()
    tpls.value = [created, ...tpls.value.filter((row) => row.id !== created.id)]
    tplId.value = created.id
    pickSpec(created)
    showDots.value = true
    pinOn.value = !(created.anchors || []).length
    const n = (created.anchors || []).length
    const m = (created.specs || []).length
    if (!n && !m) toast('页图已铺上。没认出字可点图挂点，对照表也可后贴', 'warn')
    else toast(`第 ${created.verNo} 版已铺上，抽到 ${n} 个字母、${m} 档规格`)
  } catch (e) {
    toast(e.message || '上传失败', 'warn')
  }
}

async function runOcr() {
  if (!tpl.value) return
  try {
    const payload = ocrPayload(tpl.value)
    const hits = await archiveApi.fillOcr(payload, { timeout: 60000 })
    if (!hits?.length) {
      pinOn.value = true
      showDots.value = true
      toast('没抽到字母，点图挂点，双击挂点可改横/竖', 'warn')
      return
    }
    tpl.value.anchors = hits
    showDots.value = true
    toast(`抽到 ${hits.length} 个字母，可拖到对准`)
  } catch (e) {
    pinOn.value = true
    toast(e.message || '抽字母失败，改为点图挂点', 'warn')
  }
}

function applyPaste() {
  const parsed = parseSpecTable(pasteText.value)
  if (!parsed.specs.length) {
    toast('没有读到规格行', 'warn')
    return
  }
  tpl.value.cols = parsed.cols.length ? parsed.cols : tpl.value.cols
  tpl.value.specs = parsed.specs
  pickSpec(tpl.value)
  pasteOn.value = false
  toast(`已读入 ${parsed.specs.length} 档规格`)
}

async function saveTpl() {
  if (!tpl.value) return
  try {
    const saved = await archiveApi.fillSave(tpl.value.id, {
      docId: tpl.value.docId || docId.value,
      dwgNo: tpl.value.dwgNo,
      name: tpl.value.name,
      material: tpl.value.material,
      standard: tpl.value.standard,
      imageKind: tpl.value.imageKind,
      imageBody: tpl.value.imageBody,
      anchors: tpl.value.anchors,
      cols: tpl.value.cols,
      specs: tpl.value.specs
    }, { timeout: 60000 })
    replace(saved)
    toast('本版已保存')
  } catch (e) {
    toast(e.message || '保存失败', 'warn')
  }
}

async function confirmTpl() {
  if (!checked.value) {
    toast('请先勾选「已对照总图尺寸表」', 'warn')
    return
  }
  await saveTpl()
  try {
    replace(await archiveApi.fillConfirm(tpl.value.id))
    await loadDocs()
    toast('本版已复核')
  } catch (e) {
    toast(e.message || '复核失败', 'warn')
  }
}

function print() {
  if (!tpl.value || !spec.value) {
    toast('先选一档规格', 'warn')
    return
  }
  printFill(tpl.value, spec.value)
}

function replace(row) {
  if (!row) return
  tpls.value = tpls.value.map((item) => (item.id === row.id ? row : item))
  if (!tpls.value.some((item) => item.id === row.id)) tpls.value.unshift(row)
  tplId.value = row.id
  pickSpec(row)
}

watch(tplId, () => pickSpec(tpl.value))

onMounted(async () => {
  await loadTree()
  await loadDocs()
  const q = Number(route.query.doc)
  const hit = docs.value.find((row) => row.id === q) || docs.value.find((row) => row.fillStatus !== '未生成') || docs.value[0]
  if (hit) await pickDoc(hit)
})
</script>
