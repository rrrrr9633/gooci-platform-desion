<template>
  <section class="qc-page">
    <div class="qc-hd">
      <h1>质量检验</h1>
      <span class="muted">完工 / 发货 / 手工</span>
      <div class="sp">
        <button class="qc-btn primary" @click="formOn = true">手工新建检验单</button>
      </div>
    </div>
    <div class="qc-hint">质检员填报后提交。待审核由质检主管（当前登录：{{ identity.name }}）打开检验单审核生效。发货只认已生效单。</div>

    <div class="qc-tabs">
      <div
        v-for="tab in tabs"
        :key="tab.code"
        class="qc-tab"
        :class="{ on: status === tab.code && !todayOn && !overdueOn }"
        @click="pickTab(tab.code)"
      >
        {{ tab.name }} <span class="n">{{ tab.qty }}</span>
      </div>
    </div>

    <div class="qc-filter">
      <input class="qc-w220" v-model="kw" placeholder="图号 / 任务号 / 批次" @keyup.enter="reload">
      <select v-model="cust" @change="reload">
        <option value="">全部客户</option>
        <option v-for="c in custs" :key="c" :value="c">{{ c }}</option>
      </select>
      <select v-model="type" @change="reload">
        <option value="">全部类型</option>
        <option v-for="t in types" :key="t" :value="t">{{ t }}</option>
      </select>
      <input type="date" v-model="from">
      <span class="muted">至</span>
      <input type="date" v-model="to">
      <button class="qc-btn primary" @click="reload">检索</button>
      <button class="qc-btn" :class="{ primary: todayOn }" @click="pickToday">今日待检 {{ todayQty }}</button>
      <button class="qc-btn" :class="{ primary: overdueOn }" @click="pickOverdue">
        超期未检 <span class="tag t-red">{{ overdueQty }}</span>
      </button>
    </div>

    <div class="qc-tbl">
      <table>
        <thead>
          <tr>
            <th>任务号</th><th>图号</th><th>名称</th><th>规格</th><th>批次</th>
            <th>数量</th><th>检验类型</th><th>状态</th><th>质检员</th><th>创建时间</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td class="qc-mono qc-link" @click="open(row)">{{ row.taskNo }}</td>
            <td class="qc-mono">{{ row.dwgNo }}</td>
            <td>{{ row.name }}</td>
            <td>{{ row.spec }}</td>
            <td class="qc-mono">{{ row.batchNo }}</td>
            <td class="qc-right">{{ row.qty }}</td>
            <td>{{ row.inspectType }}</td>
            <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
            <td>{{ row.inspector }}</td>
            <td class="muted">{{ row.createdAt }}</td>
            <td>
              <div class="qc-ops">
                <span class="qc-link" @click="open(row)">{{ act(row.status) }}</span>
                <span class="qc-link" @click="printRow(row)">打印</span>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="11" class="empty">暂无符合条件的检验任务</td>
          </tr>
        </tbody>
      </table>
    </div>

    <QcCreateModal v-if="formOn" :types="types" :grades="grades" :prod-types="prodTypes" @close="formOn = false" @ok="onSaved" />
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { qcApi } from './api'
import { frozen, stClass } from './format'
import { sendToPrinter } from './printSheet'
import { toast } from '../../shell/ui/notice'
import { identity } from '../../shell/identity'
import QcCreateModal from './QcCreateModal.vue'

const router = useRouter()
const kw = ref('')
const cust = ref('')
const type = ref('')
const from = ref('2026-11-01')
const to = ref('2026-11-24')
const status = ref('全部')
const todayOn = ref(false)
const overdueOn = ref(false)
const tabs = ref([])
const rows = ref([])
const custs = ref([])
const types = ref([])
const grades = ref([])
const prodTypes = ref(['螺栓', '螺母', '垫片'])
const todayQty = ref(0)
const overdueQty = ref(0)
const formOn = ref(false)

function pickTab(code) {
  status.value = code
  todayOn.value = false
  overdueOn.value = false
  reload()
}

function pickToday() {
  if (todayOn.value) {
    todayOn.value = false
    status.value = '全部'
  } else {
    todayOn.value = true
    overdueOn.value = false
    status.value = '待检'
  }
  reload()
}

function pickOverdue() {
  if (overdueOn.value) {
    overdueOn.value = false
    status.value = '全部'
  } else {
    overdueOn.value = true
    todayOn.value = false
    status.value = '待检'
  }
  reload()
}

function act(s) {
  if (s === '待审核') return '审核'
  if (frozen(s)) return '查看'
  return '填报'
}

async function reload() {
  try {
    const board = await qcApi.board({
      kw: kw.value,
      cust: cust.value,
      type: type.value,
      from: from.value,
      to: to.value,
      status: todayOn.value || overdueOn.value ? '全部' : status.value,
      today: todayOn.value ? '1' : '',
      overdue: overdueOn.value ? '1' : '',
      day: '2026-11-24'
    })
    tabs.value = board.tabs || []
    rows.value = board.rows || []
    custs.value = board.custs || []
    types.value = board.types || []
    grades.value = board.grades || []
    prodTypes.value = board.prodTypes?.length ? board.prodTypes : ['螺栓', '螺母', '垫片']
    todayQty.value = board.todayQty || 0
    overdueQty.value = board.overdueQty || 0
  } catch (e) {
    toast(e.message || '检验任务加载失败', 'warn')
  }
}

function open(row) {
  router.push('/inspection/' + row.id)
}

async function printRow(row) {
  try {
    const task = await qcApi.one(row.id)
    sendToPrinter(task)
  } catch (e) {
    toast(e.message || '无法打印', 'warn')
  }
}

function onSaved(row) {
  formOn.value = false
  if (row?.id) router.push('/inspection/' + row.id)
  else reload()
}

onMounted(reload)
</script>
