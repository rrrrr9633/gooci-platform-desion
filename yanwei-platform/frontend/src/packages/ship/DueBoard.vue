<template>
  <section class="ship-page">
    <div class="ship-hd">
      <h1>交期计划看板</h1>
      <span class="muted">生产待发报表</span>
      <div class="sp">
        <button class="ship-btn" @click="exportCsv">导出报表</button>
        <button class="ship-btn primary" @click="reload">刷新</button>
      </div>
    </div>
    <div class="ship-hint">发货状态与订单同源：一处更新，本看板、发货进度、订单详情同步。已发完的行自动消失；逾期行一直留到发完。</div>

    <div class="ship-tabs">
      <div
        v-for="t in tabs"
        :key="t.code"
        class="ship-tab"
        :class="{ on: tab === t.code }"
        @click="tab = t.code; reload()"
      >
        {{ t.name }} <span class="n">{{ t.qty }}</span>
      </div>
    </div>

    <div class="ship-filter">
      <select v-model="cust" @change="reload">
        <option value="">全部客户</option>
        <option v-for="c in custs" :key="c" :value="c">{{ c }}</option>
      </select>
      <input class="ship-w220" v-model="kw" placeholder="订单 / 图号…" @keyup.enter="reload">
      <button class="ship-btn primary" @click="reload">检索</button>
    </div>

    <div class="ship-tbl">
      <table>
        <thead>
          <tr>
            <th>交期</th><th>订单号</th><th>客户</th><th>图号</th><th>名称</th><th>规格</th>
            <th>订单</th><th>已发</th><th>未发</th><th>行交期备注</th><th>状态</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.lineId" :class="{ 'due-over': row.overdue, 'due-today': row.today }">
            <td>
              {{ row.dueDate }}
              <span v-if="row.overdue" class="tag t-red">逾期</span>
              <span v-else-if="row.today" class="tag t-orange">今</span>
            </td>
            <td class="ship-mono">{{ row.orderNo }}</td>
            <td>{{ row.custName }}</td>
            <td class="ship-mono">{{ row.dwgNo }}</td>
            <td>{{ row.name }}</td>
            <td>{{ row.spec }}</td>
            <td class="ship-right">{{ row.qty }}</td>
            <td class="ship-right">{{ row.sentQty }}</td>
            <td class="ship-right">{{ row.pendingQty }}</td>
            <td class="muted">{{ row.dueNote }}</td>
            <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
            <td>
              <div class="ship-ops">
                <span class="ship-link" @click="openDelay(row)">延后</span>
                <span class="ship-link" @click="router.push('/delivery')">发货</span>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length"><td colspan="12" class="empty">无待发明细</td></tr>
        </tbody>
      </table>
    </div>

    <div v-if="delayRow" class="ship-mask" @click.self="delayRow = null">
      <div class="ship-modal" style="width:min(480px,94vw)">
        <div class="ov-hd"><b>调整行交期 · {{ delayRow.dwgNo }}</b></div>
        <div class="ov-bd">
          <div class="ship-hint" style="margin-bottom:10px">按订单管控交期；追加物料可单独改这一行，不带动整单其他行。</div>
          <div class="ship-form">
            <div class="ship-fld"><label>当前交期</label><input :value="delayRow.dueDate" readonly></div>
            <div class="ship-fld"><label>新交期</label><input type="date" v-model="newDue"></div>
            <div class="ship-fld" style="grid-column:1 / -1"><label>原因</label><input v-model="reason"></div>
          </div>
        </div>
        <div class="ov-ft">
          <button class="ship-btn" @click="delayRow = null">取消</button>
          <button class="ship-btn primary" @click="applyDelay">确认延后</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { shipApi } from './api'
import { stClass } from './format'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const tab = ref('全部')
const cust = ref('')
const kw = ref('')
const tabs = ref([])
const custs = ref([])
const rows = ref([])
const delayRow = ref(null)
const newDue = ref('2026-11-30')
const reason = ref('客户通知延后')

async function reload() {
  try {
    const board = await shipApi.due({ tab: tab.value, cust: cust.value, kw: kw.value, day: '2026-11-24' })
    tabs.value = board.tabs || []
    custs.value = board.custs || []
    rows.value = board.rows || []
  } catch (e) {
    toast(e.message || '交期看板加载失败', 'warn')
  }
}

function openDelay(row) {
  delayRow.value = row
  newDue.value = '2026-11-30'
  reason.value = '客户通知延后'
}

async function applyDelay() {
  const board = await shipApi.delay(delayRow.value.lineId, { dueDate: newDue.value, note: '已延后 → ' + newDue.value + ' · ' + reason.value })
  tabs.value = board.tabs || []
  custs.value = board.custs || []
  rows.value = board.rows || []
  delayRow.value = null
  toast('行交期已更新')
}

function exportCsv() {
  const head = ['交期', '订单号', '客户', '图号', '名称', '规格', '订单', '已发', '未发', '备注', '状态']
  const body = rows.value.map((r) => [r.dueDate, r.orderNo, r.custName, r.dwgNo, r.name, r.spec, r.qty, r.sentQty, r.pendingQty, r.dueNote, r.status].join(','))
  const blob = new Blob(['\ufeff' + [head.join(','), ...body].join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = '交期计划.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

onMounted(reload)
</script>
