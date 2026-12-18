<template>
  <section class="ar-page">
    <div class="ar-hd">
      <h1>图纸匹配规则</h1>
      <span class="muted">基础：图号 + 材质 → 填参模板 · 特殊：主图号带出 001/002/003 分图</span>
      <div class="sp">
        <button class="ar-btn primary" @click="openAdd">＋ 新增规则</button>
      </div>
    </div>
    <div class="ar-hint">
      螺栓、螺母、防护件同一材质可对应多套零件模板；有确定规则则订单自动匹配，无规则则订单完工后手动选填参版。多套命中靠点击选，一期先做简单规则。
    </div>

    <div class="ar-grid-match">
      <div class="ar-panel">
        <div class="ar-phd">
          <h3>自动匹配规则表</h3>
          <div class="sp">
            <label class="ar-search" style="margin:0;width:180px">
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <circle cx="7" cy="7" r="4.2" fill="none" stroke="currentColor" stroke-width="1.4"/>
                <path d="M10.2 10.2L13.5 13.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/>
              </svg>
              <input v-model="kw" placeholder="图号 / 材质…">
            </label>
          </div>
        </div>
        <div class="ar-pbd nopad ar-tbl">
          <table>
            <thead>
              <tr>
                <th>图号规则</th>
                <th>材质</th>
                <th>零件类型</th>
                <th>绑定模板</th>
                <th>匹配方式</th>
                <th>最近命中</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in shown" :key="row.id">
                <td class="ar-mono">{{ row.dwgPat }}</td>
                <td class="ar-mono">{{ row.material || '（不限）' }}</td>
                <td>{{ row.partType || '—' }}</td>
                <td>{{ row.tplName || '—' }}</td>
                <td>
                  <span class="tag" :class="row.matchMode === '自动' ? 't-green' : 't-orange'">{{ row.matchMode }}</span>
                </td>
                <td class="muted">{{ row.lastHit || '—' }}</td>
                <td>
                  <span class="ar-link" @click="openEdit(row)">改</span>
                  <span class="ar-link red" style="margin-left:8px" @click="remove(row)">删</span>
                </td>
              </tr>
              <tr v-if="!shown.length">
                <td colspan="7" class="empty">无匹配规则</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <div class="ar-panel">
        <div class="ar-phd"><h3>订单行试算</h3></div>
        <div class="ar-pbd">
          <div class="ar-fld">
            <label>图号</label>
            <input v-model="trial.dwg" placeholder="订单行图号" @input="onTrial">
          </div>
          <div class="ar-fld">
            <label>材质</label>
            <input v-model="trial.material" placeholder="订单行材质" @input="onTrial">
          </div>
          <div v-if="result" class="match-box">
            <div>
              <span class="tag" :class="stClass(result.status)">{{ result.status }}</span>
              <span v-if="result.picked" class="muted" style="margin-left:8px">{{ result.picked.tplName || '未绑模板' }}</span>
            </div>
            <div class="muted" style="margin-top:8px">{{ result.hint }}</div>
            <table v-if="result.hits?.length" class="ar-mini">
              <thead><tr><th>规则</th><th>零件</th><th>模板</th><th></th></tr></thead>
              <tbody>
                <tr v-for="h in result.hits" :key="h.ruleId">
                  <td class="ar-mono">{{ h.dwgPat }}</td>
                  <td>{{ h.partType }}</td>
                  <td>{{ h.tplName || '—' }}</td>
                  <td>
                    <span v-if="h.docId || h.tplId" class="ar-link" @click="goFill(h)">去填参</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div class="ar-phd" style="border-top:1px solid #eeeae2"><h3>多图号检索</h3></div>
        <div class="ar-pbd">
          <div class="ar-fld">
            <label>输入主图号</label>
            <input v-model="packKw" placeholder="HC-5-2001" @input="onPack">
          </div>
          <div class="muted" style="margin:-4px 0 8px">主图后缀 001 / 002 / 003 一次性带出全部分图</div>
          <table v-if="pack.items?.length" class="ar-mini">
            <thead><tr><th>分图号</th><th>说明</th><th>零件</th></tr></thead>
            <tbody>
              <tr v-for="it in pack.items" :key="it.dwgNo">
                <td class="ar-mono">
                  <span v-if="it.docId" class="ar-link" @click="router.push({ path: '/draw-fill', query: { doc: String(it.docId) } })">{{ it.dwgNo }}</span>
                  <span v-else>{{ it.dwgNo }}</span>
                </td>
                <td>{{ it.note }}</td>
                <td>{{ it.partType }}</td>
              </tr>
            </tbody>
          </table>
          <div v-else class="muted">{{ pack.note || '未命中多图号规则。可试 HC-5-2001 或 W1713.1' }}</div>
          <div class="ar-hint" style="margin:12px 0 0">无规则时：订单完工后手选填参版，不阻断发货登记。</div>
        </div>
      </div>
    </div>

    <div v-if="formOn" class="mask" @click.self="formOn = false">
      <div class="modal" style="width:min(520px,92vw)">
        <div class="ov-hd"><b>{{ form.id ? '修改匹配规则' : '新增匹配规则' }}</b></div>
        <div class="ov-bd">
          <div class="ar-form">
            <div class="ar-fld">
              <label>图号规则</label>
              <input v-model="form.dwgPat" placeholder="精确 W1713.1，或前缀 HC-5-1234*">
            </div>
            <div class="ar-fld">
              <label>材质（空=不限）</label>
              <input v-model="form.material" placeholder="如 25Cr2MoVA">
            </div>
            <div class="ar-fld">
              <label>零件类型</label>
              <input v-model="form.partType" placeholder="螺栓 / 螺母 / 垫片">
            </div>
            <div class="ar-fld">
              <label>匹配方式</label>
              <select v-model="form.matchMode">
                <option value="自动">自动</option>
                <option value="手动">手动 · 完工后手选</option>
              </select>
            </div>
            <div class="ar-fld" style="grid-column:1 / -1">
              <label>绑定填参模板</label>
              <select :value="form.tplId == null ? '' : String(form.tplId)" @change="pickTpl(form, $event.target.value)">
                <option value="">手写名称（还没有填参版）</option>
                <option v-for="t in tpls" :key="t.id" :value="String(t.id)">{{ t.name }} · {{ t.dwgNo }}</option>
              </select>
            </div>
            <div v-if="!form.tplId" class="ar-fld" style="grid-column:1 / -1">
              <label>模板名称</label>
              <input v-model="form.tplName" placeholder="如 螺栓通用尺寸表 V3">
            </div>
          </div>
        </div>
        <div class="ov-ft">
          <button class="ar-btn" @click="formOn = false">取消</button>
          <button class="ar-btn primary" @click="submit">确定</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { archiveApi } from './api'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const rules = ref([])
const tpls = ref([])
const kw = ref('')
const packKw = ref('')
const pack = ref({ items: [] })
const trial = reactive({ dwg: '', material: '' })
const result = ref(null)
const formOn = ref(false)
const form = reactive(blankForm())
let trialTimer = 0
let packTimer = 0

const shown = computed(() => {
  const q = kw.value.trim()
  if (!q) return rules.value
  return rules.value.filter((row) => [row.dwgPat, row.material, row.partType, row.tplName].join(' ').includes(q))
})

function blankForm() {
  return { id: null, dwgPat: '', material: '', partType: '', tplId: null, tplName: '', matchMode: '自动' }
}

function apply(board) {
  rules.value = board?.rules || []
  tpls.value = board?.tpls || []
}

function pickTpl(row, val) {
  if (!val) {
    row.tplId = null
    return
  }
  const id = Number(val)
  const t = tpls.value.find((x) => x.id === id)
  row.tplId = id
  if (t) row.tplName = t.name
}

function stClass(s) {
  if (s === '自动') return 't-green'
  if (s === '需点选') return 't-orange'
  if (s === '手动') return 't-orange'
  return 't-gray'
}

function onTrial() {
  clearTimeout(trialTimer)
  trialTimer = setTimeout(runTrial, 280)
}

function onPack() {
  clearTimeout(packTimer)
  packTimer = setTimeout(runPack, 280)
}

async function runTrial() {
  if (!trial.dwg.trim()) {
    result.value = null
    return
  }
  result.value = await archiveApi.matchResolve({ dwg: trial.dwg, material: trial.material })
}

async function runPack() {
  pack.value = await archiveApi.matchPacks(packKw.value)
}

function openAdd() {
  Object.assign(form, blankForm())
  formOn.value = true
}

function openEdit(row) {
  Object.assign(form, blankForm(), {
    id: row.id,
    dwgPat: row.dwgPat || '',
    material: row.material || '',
    partType: row.partType || '',
    tplId: row.tplId || null,
    tplName: row.tplName || '',
    matchMode: row.matchMode || '自动'
  })
  formOn.value = true
}

async function submit() {
  if (!form.dwgPat.trim()) {
    toast('请填写图号规则', 'warn')
    return
  }
  const body = {
    dwgPat: form.dwgPat.trim(),
    material: form.material.trim(),
    partType: form.partType.trim(),
    tplId: form.tplId,
    tplName: form.tplName.trim(),
    matchMode: form.matchMode
  }
  apply(form.id ? await archiveApi.matchUpdate(form.id, body) : await archiveApi.matchAdd(body))
  formOn.value = false
  toast(form.id ? '规则已改' : '规则已新增')
}

async function remove(row) {
  if (!row.id) return
  apply(await archiveApi.matchRemove(row.id))
}

function goFill(h) {
  const q = {}
  if (h.docId) q.doc = String(h.docId)
  router.push({ path: '/draw-fill', query: q })
}

onMounted(async () => {
  apply(await archiveApi.matchBoard())
  await runTrial()
  await runPack()
})
</script>
