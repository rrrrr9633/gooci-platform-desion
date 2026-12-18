<template>
  <section class="od-page">
    <div class="od-hd">
      <h1>销售订单</h1>
      <div class="sp">
        <button class="od-btn" @click="exportCsv">导出</button>
        <button class="od-btn" @click="impOn = true">拆表导入</button>
        <button class="od-btn primary" @click="formOn = true">新建订单</button>
      </div>
    </div>

    <div class="od-tabs">
      <div
        v-for="tab in tabs"
        :key="tab.code"
        class="od-tab"
        :class="{ on: status === tab.code }"
        @click="status = tab.code; reload()"
      >
        {{ tab.name }} <span class="n">{{ tab.qty }}</span>
      </div>
    </div>

    <div class="od-filter">
      <input class="od-w220" v-model="kw" placeholder="订单号 / 客户 / 图号" @keyup.enter="reload">
      <select v-model="cust" @change="reload">
        <option value="">全部客户</option>
        <option v-for="c in custOpts" :key="c.custCode" :value="c.custCode">{{ c.custName }}</option>
      </select>
      <select v-model="year" @change="onYear">
        <option>2026 年</option>
        <option>2025 年</option>
        <option>全部年份</option>
      </select>
      <input type="date" v-model="from">
      <span class="muted">至</span>
      <input type="date" v-model="to">
      <select v-model="pay" @change="reload">
        <option>全部回款</option>
        <option>未收款</option>
        <option>部分回款</option>
        <option>已结清</option>
      </select>
      <select v-model="type" @change="reload">
        <option>全部类型</option>
        <option>急单</option>
        <option>正常订单</option>
        <option>备品备件</option>
        <option>修复件</option>
      </select>
      <button class="od-btn primary" @click="reload">检索</button>
      <button class="od-btn" @click="urgentOnly">急单入口</button>
      <button class="od-btn" @click="router.push('/customers')">客户归档</button>
    </div>

    <div class="od-tbl">
      <table>
        <thead>
          <tr>
            <th>订单号</th>
            <th>客户</th>
            <th>合同号</th>
            <th>下单日期</th>
            <th>交期</th>
            <th>金额</th>
            <th>回款</th>
            <th>类型</th>
            <th>明细/进度</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td class="od-mono od-link" @click="open(row)">{{ row.orderNo }}</td>
            <td>
              {{ row.custName }}
              <span v-if="row.parentCode === 'retail'" class="muted"> {{ row.realCust }}</span>
            </td>
            <td class="od-mono">{{ row.contractNo || '—' }}</td>
            <td>{{ row.orderDate }}</td>
            <td>
              {{ row.dueDate }}
              <span v-if="row.urgent" class="tag t-red" style="margin-left:4px">急</span>
            </td>
            <td class="od-right">{{ money(row.amount) }}</td>
            <td><span class="tag" :class="payClass(row.payStatus)">{{ row.payStatus }}</span></td>
            <td><span class="tag" :class="typeClass(row.orderType)">{{ typeLabel(row.orderType) }}</span></td>
            <td>
              <span class="od-prog"><i :style="{ width: (row.progress || 0) + '%' }"></i></span>
              <span class="muted">{{ row.progress || 0 }}%</span>
            </td>
            <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
            <td>
              <div class="od-ops">
                <span class="od-link" @click="open(row)">详情</span>
                <span class="od-link" @click="router.push('/draw-fill')">填参</span>
                <span class="od-link" @click="router.push('/delivery')">发货</span>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="11" class="empty">暂无符合条件的订单</td>
          </tr>
        </tbody>
      </table>
    </div>

    <OrderFormModal v-if="formOn" @close="formOn = false" @ok="onSaved" />
    <ImportModal v-if="impOn" @close="impOn = false" @ok="onImported" />
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { orderApi } from './api'
import { money, payClass, stClass, typeClass, typeLabel } from './format'
import { toast } from '../../shell/ui/notice'
import OrderFormModal from './OrderFormModal.vue'
import ImportModal from './ImportModal.vue'

const router = useRouter()
const rows = ref([])
const tabs = ref([])
const custOpts = ref([])
const kw = ref('')
const cust = ref('')
const year = ref('2026 年')
const from = ref('2026-11-01')
const to = ref('2026-11-30')
const pay = ref('全部回款')
const type = ref('全部类型')
const status = ref('全部')
const formOn = ref(false)
const impOn = ref(false)

async function reload() {
  try {
    const board = await orderApi.board({
      kw: kw.value,
      cust: cust.value,
      year: year.value,
      from: from.value,
      to: to.value,
      pay: pay.value,
      type: type.value,
      status: status.value
    })
    rows.value = board.rows || []
    tabs.value = board.tabs || []
  } catch (e) {
    toast(e.message || '订单接口不可用', 'warn')
  }
}

function urgentOnly() {
  type.value = '急单'
  status.value = '全部'
  reload()
}

function onYear() {
  if (year.value === '2026 年') {
    from.value = '2026-11-01'
    to.value = '2026-11-30'
  } else {
    from.value = ''
    to.value = ''
  }
  reload()
}

function open(row) {
  router.push('/orders/' + row.id)
}

function exportCsv() {
  const head = ['订单号', '客户', '真实客户', '合同号', '下单日期', '交期', '金额', '回款', '类型', '进度', '状态']
  const body = rows.value.map((r) => [r.orderNo, r.custName, r.realCust, r.contractNo, r.orderDate, r.dueDate, r.amount, r.payStatus, r.orderType, r.progress, r.status].join(','))
  const blob = new Blob(['\ufeff' + [head.join(','), ...body].join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = '销售订单.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

function onSaved(row) {
  formOn.value = false
  if (row?.id) router.push('/orders/' + row.id)
  else reload()
}

function onImported(row) {
  impOn.value = false
  if (row?.id) router.push('/orders/' + row.id)
  else reload()
}

onMounted(async () => {
  try {
    const list = await orderApi.customers()
    custOpts.value = list.filter((c) => !c.parentCode)
  } catch { /* 后端未起时筛选项为空 */ }
  reload()
})
</script>
