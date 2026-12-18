<template>
  <section class="qc-page">
    <div class="qc-hd">
      <h1>检验标准区间维护</h1>
      <span class="muted">材质牌号 × 产品类型 × 执行标准</span>
      <div class="sp">
        <button class="qc-btn" @click="logOn = true">查看变更记录</button>
        <button class="qc-btn" @click="save">保存</button>
        <button class="qc-btn primary" @click="publish">发布新版本</button>
      </div>
    </div>
    <div class="qc-hint">同一牌号做螺栓与螺母强度要求不同，产品类型必须作为独立维度。区间余量默认 5%。已建检验单不回写。</div>

    <div class="qc-split">
      <div class="qc-box">
        <h4>材质牌号 <span class="ar"><button class="qc-btn" @click="gradeOn = true">＋</button></span></h4>
        <div class="qc-tree">
          <div
            v-for="g in grades"
            :key="g.code"
            class="qc-tn"
            :class="{ on: grade === g.code }"
            @click="pickGrade(g.code)"
          >◈ {{ g.code }}</div>
        </div>
      </div>

      <div class="qc-box">
        <h4>
          区间表 · {{ grade }}
          <span class="ar">
            <div class="qc-tabs" style="border:none;padding:0;background:transparent">
              <div v-for="p in prodTypes" :key="p" class="qc-tab" :class="{ on: prod === p }" @click="pickProd(p)">{{ p }}</div>
            </div>
          </span>
        </h4>
        <div class="qc-toolbar">
          <button class="qc-btn" @click="addRow">＋ 新增行</button>
          <button class="qc-btn" @click="pickFile">导入 Excel</button>
          <button class="qc-btn" @click="exportCsv">导出</button>
          <input ref="fileEl" type="file" accept=".csv,text/csv" hidden @change="importCsv">
          <span class="muted" style="margin-left:auto">执行标准：{{ stdRef || '—' }} · 版本 {{ ver }}（{{ status }}）</span>
        </div>
        <div class="qc-tbl" style="border:none;border-radius:0">
          <table>
            <thead>
              <tr>
                <th>检验项目</th><th>单位</th><th>标准依据</th><th>下限</th><th>上限</th>
                <th>修约位数</th><th>余量比例</th><th>自动生成</th><th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, i) in rows" :key="row.id || i">
                <td><input class="qc-cell" v-model="row.itemName"></td>
                <td><input class="qc-cell qc-cell-sm" v-model="row.unit"></td>
                <td><input class="qc-cell" v-model="row.stdRef"></td>
                <td><input class="qc-cell qc-cell-sm" v-model="row.loVal"></td>
                <td><input class="qc-cell qc-cell-sm" v-model="row.hiVal"></td>
                <td><input class="qc-cell qc-cell-sm" v-model.number="row.decPlaces" type="number" min="0" max="4"></td>
                <td><input class="qc-cell qc-cell-sm" v-model="row.margin"></td>
                <td>
                  <select class="qc-cell" v-model="row.autoGen">
                    <option :value="true">是</option>
                    <option :value="false">否</option>
                  </select>
                </td>
                <td><span class="qc-link red" @click="rows.splice(i, 1)">删除</span></td>
              </tr>
              <tr v-if="!rows.length">
                <td colspan="9" class="empty">该牌号 × 产品类型尚无区间行</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <div v-if="logOn" class="qc-mask" @click.self="logOn = false">
      <div class="qc-modal">
        <div class="ov-hd"><b>区间变更记录 · {{ grade }} / {{ prod }}</b></div>
        <div class="ov-bd" style="padding:0">
          <table class="qc-mini">
            <thead><tr><th>时间</th><th>动作</th><th>版本</th><th>说明</th><th>操作人</th></tr></thead>
            <tbody>
              <tr v-for="l in logs" :key="l.id">
                <td class="muted">{{ l.logAt }}</td>
                <td>{{ l.action }}</td>
                <td class="qc-mono">{{ l.ver }}</td>
                <td>{{ l.detail }}</td>
                <td>{{ l.operator }}</td>
              </tr>
              <tr v-if="!logs.length"><td colspan="5" class="empty">暂无变更</td></tr>
            </tbody>
          </table>
        </div>
        <div class="ov-ft"><button class="qc-btn" @click="logOn = false">关闭</button></div>
      </div>
    </div>

    <div v-if="gradeOn" class="qc-mask" @click.self="gradeOn = false">
      <div class="qc-modal" style="width:min(420px,94vw)">
        <div class="ov-hd"><b>新增材质牌号</b></div>
        <div class="ov-bd">
          <div class="qc-form" style="grid-template-columns:1fr;padding:0">
            <div class="qc-fld"><label>牌号</label><input v-model="newGrade" placeholder="如 35CrMoA"></div>
            <div class="qc-fld"><label>执行标准</label><input v-model="newRef" placeholder="GB/T 3077-2015"></div>
          </div>
        </div>
        <div class="ov-ft">
          <button class="qc-btn" @click="gradeOn = false">取消</button>
          <button class="qc-btn primary" @click="addGrade">确定</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { qcApi } from './api'
import { toast } from '../../shell/ui/notice'

const grades = ref([])
const prodTypes = ref(['螺栓', '螺母', '垫片'])
const grade = ref('35CrMoA')
const prod = ref('螺栓')
const stdRef = ref('')
const ver = ref('V1')
const status = ref('已发布')
const rows = ref([])
const logs = ref([])
const logOn = ref(false)
const gradeOn = ref(false)
const newGrade = ref('')
const newRef = ref('GB/T 3077-2015')
const fileEl = ref(null)

function apply(board) {
  grades.value = board.grades || []
  prodTypes.value = board.prodTypes?.length ? board.prodTypes : ['螺栓', '螺母', '垫片']
  grade.value = board.grade
  prod.value = board.prodType
  stdRef.value = board.stdRef || ''
  ver.value = board.ver || 'V1'
  status.value = board.status || ''
  rows.value = (board.rows || []).map((r) => ({ ...r }))
  logs.value = board.logs || []
}

async function reload() {
  try {
    apply(await qcApi.std({ grade: grade.value, prod: prod.value }))
  } catch (e) {
    toast(e.message || '区间表加载失败', 'warn')
  }
}

function pickGrade(code) {
  grade.value = code
  reload()
}

function pickProd(p) {
  prod.value = p
  reload()
}

function payload() {
  return {
    gradeCode: grade.value,
    prodType: prod.value,
    rows: rows.value.map((r) => ({
      ...r,
      loVal: r.loVal === '' || r.loVal == null ? 0 : Number(r.loVal),
      hiVal: r.hiVal === '' || r.hiVal == null ? 0 : Number(r.hiVal),
      decPlaces: Number(r.decPlaces) || 0,
      autoGen: r.autoGen === true || r.autoGen === 'true'
    }))
  }
}

function addRow() {
  rows.value.push({
    itemName: '',
    unit: 'MPa',
    stdRef: stdRef.value || 'GB/T 3077',
    loVal: 0,
    hiVal: 0,
    decPlaces: 0,
    margin: '5%',
    autoGen: true
  })
}

async function save() {
  try {
    apply(await qcApi.saveStd(payload()))
    toast('区间表已保存为 ' + ver.value)
  } catch (e) {
    toast(e.message || '保存失败', 'warn')
  }
}

async function publish() {
  try {
    apply(await qcApi.publishStd(payload()))
    toast('新版本 ' + ver.value + ' 已发布')
  } catch (e) {
    toast(e.message || '发布失败', 'warn')
  }
}

async function addGrade() {
  if (!newGrade.value.trim()) {
    toast('请填写牌号', 'warn')
    return
  }
  try {
    apply(await qcApi.addGrade({ gradeCode: newGrade.value.trim(), stdRef: newRef.value.trim() }))
    gradeOn.value = false
    newGrade.value = ''
    toast('牌号已加入')
  } catch (e) {
    toast(e.message || '新增失败', 'warn')
  }
}

function exportCsv() {
  const head = '检验项目,单位,标准依据,下限,上限,修约位数,余量比例,自动生成'
  const body = rows.value.map((r) => [r.itemName, r.unit, r.stdRef, r.loVal, r.hiVal, r.decPlaces, r.margin, r.autoGen ? '是' : '否'].join(',')).join('\n')
  const blob = new Blob(['\ufeff' + head + '\n' + body], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = `${grade.value}-${prod.value}.csv`
  a.click()
  URL.revokeObjectURL(a.href)
}

function pickFile() {
  fileEl.value?.click()
}

function importCsv(ev) {
  const file = ev.target.files?.[0]
  ev.target.value = ''
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    const text = String(reader.result || '').replace(/^\ufeff/, '')
    const lines = text.split(/\r?\n/).filter((l) => l.trim())
    const start = lines[0] && lines[0].includes('检验项目') ? 1 : 0
    const next = []
    for (const line of lines.slice(start)) {
      const c = line.split(',').map((s) => s.trim())
      if (!c[0]) continue
      next.push({
        itemName: c[0],
        unit: c[1] || '',
        stdRef: c[2] || '',
        loVal: Number(c[3]) || 0,
        hiVal: Number(c[4]) || 0,
        decPlaces: Number(c[5]) || 0,
        margin: c[6] || '5%',
        autoGen: c[7] !== '否'
      })
    }
    if (!next.length) {
      toast('没有读到区间行', 'warn')
      return
    }
    rows.value = next
    toast('已读入 ' + next.length + ' 行，点保存写入库')
  }
  reader.readAsText(file)
}

onMounted(reload)
</script>
