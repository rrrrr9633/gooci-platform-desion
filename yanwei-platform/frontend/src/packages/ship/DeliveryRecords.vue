<template>
  <section class="ship-page">
    <div class="ship-hd">
      <h1>发货记录查询</h1>
      <span class="muted">按日期 / 客户 / 图号 / 订单 / 发货单</span>
      <div class="sp">
        <button class="ship-btn" @click="exportCsv">导出对账清单</button>
      </div>
    </div>

    <div class="ship-filter">
      <input type="date" v-model="from">
      <span class="muted">至</span>
      <input type="date" v-model="to">
      <input class="ship-w220" v-model="kw" placeholder="客户 / 图号 / 订单号…" @keyup.enter="reload">
      <select v-model="cust">
        <option value="">全部客户</option>
        <option>哈汽</option>
        <option>东汽</option>
        <option>上汽</option>
        <option>北方重工</option>
      </select>
      <select v-model="rpt">
        <option value="">全部报告状态</option>
        <option>已生成</option>
        <option>待生成</option>
        <option>已补打</option>
      </select>
      <button class="ship-btn primary" @click="reload">查询</button>
    </div>

    <div class="ship-tbl">
      <table>
        <thead>
          <tr>
            <th>发货单号</th><th>日期</th><th>客户</th><th>图号</th><th>名称</th>
            <th>数量</th><th>批次</th><th>检验单</th><th>报告状态</th><th>物流</th><th>操作人</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td class="ship-mono">{{ row.shipNo }}</td>
            <td>{{ row.shipDate }}</td>
            <td>{{ row.custName }}</td>
            <td class="ship-mono">{{ row.dwgNo }}</td>
            <td>{{ row.name }}</td>
            <td class="ship-right">{{ row.qty }}</td>
            <td class="ship-mono">{{ row.batchNo }}</td>
            <td class="ship-mono">{{ row.qcTaskNo || '—' }}</td>
            <td><span class="tag" :class="stClass(row.reportStatus)">{{ row.reportStatus }}</span></td>
            <td>{{ row.logistics }}</td>
            <td>{{ row.operator }}</td>
            <td>
              <div class="ship-ops">
                <span v-if="row.reportStatus === '待生成' || row.reportStatus === '未生成'" class="ship-link" @click="router.push('/report')">生成</span>
                <span v-else class="ship-link" @click="preview(row)">报告</span>
                <span class="ship-link" @click="reprint(row)">补打</span>
                <span class="ship-link" @click="exportOne(row)">导出</span>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length"><td colspan="12" class="empty">暂无发货记录</td></tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { shipApi } from './api'
import { stClass } from './format'
import { printReports } from './printSheet'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const from = ref('2026-11-01')
const to = ref('2026-11-24')
const kw = ref('')
const cust = ref('')
const rpt = ref('')
const rows = ref([])

async function reload() {
  try {
    rows.value = await shipApi.records({ from: from.value, to: to.value, kw: kw.value, cust: cust.value, rpt: rpt.value })
  } catch (e) {
    toast(e.message || '发货记录加载失败', 'warn')
  }
}

async function preview(row) {
  if (!row.reportId) {
    toast('该行尚无报告', 'warn')
    return
  }
  const one = await shipApi.report(row.reportId)
  printReports([one], false)
}

async function reprint(row) {
  if (!row.reportId) {
    toast('该行尚无报告可补打', 'warn')
    return
  }
  const one = await shipApi.reprint(row.reportId)
  printReports([one], true)
  toast('补打沿用原编号，已加水印')
  reload()
}

function exportOne(row) {
  const blob = new Blob(['\ufeff' + [row.shipNo, row.shipDate, row.custName, row.dwgNo, row.name, row.qty].join(',')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = row.shipNo + '.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

function exportCsv() {
  const head = ['发货单号', '日期', '客户', '图号', '名称', '数量', '批次', '检验单', '报告状态', '物流', '操作人']
  const body = rows.value.map((r) => [r.shipNo, r.shipDate, r.custName, r.dwgNo, r.name, r.qty, r.batchNo, r.qcTaskNo, r.reportStatus, r.logistics, r.operator].join(','))
  const blob = new Blob(['\ufeff' + [head.join(','), ...body].join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = '发货记录.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

onMounted(reload)
</script>
