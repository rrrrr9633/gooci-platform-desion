<template>
  <section class="ship-page">
    <div class="ship-hd">
      <h1>发货进度看板</h1>
      <span class="muted">面向老板与销售</span>
      <div class="sp">
        <button class="ship-btn" @click="load">刷新</button>
        <button class="ship-btn" @click="exportCsv">导出</button>
      </div>
    </div>
    <div class="ship-hint">数据截至 {{ board.day }} · 指标来自订单行与发货单回写</div>

    <div class="ship-kpis">
      <div class="ship-kpi" @click="toast('今日应发：交期为今日且未发完 ' + board.todayDue + ' 行')">
        <div class="lb">今日应发</div>
        <div class="num" style="color:#6b5344">{{ board.todayDue }}</div>
        <div class="foot">晨会安排发货</div>
      </div>
      <div class="ship-kpi" @click="toast('今日已发：当日确认发货单行 ' + board.todaySent)">
        <div class="lb">今日已发</div>
        <div class="num" style="color:#2f6b45">{{ board.todaySent }}</div>
        <div class="foot">核对当日产出</div>
      </div>
      <div class="ship-kpi" @click="toast('逾期未发：' + board.overdue + ' 行')">
        <div class="lb">逾期未发</div>
        <div class="num" style="color:#8a3d35">{{ board.overdue }}</div>
        <div class="foot">预警避免漏单</div>
      </div>
      <div class="ship-kpi">
        <div class="lb">在制订单</div>
        <div class="num" style="color:#3a5d66">{{ board.inWork }}</div>
        <div class="foot">掌握在手任务</div>
      </div>
      <div class="ship-kpi">
        <div class="lb">本月发货量</div>
        <div class="num">{{ board.monthQty }}</div>
        <div class="foot">月度经营</div>
      </div>
      <div class="ship-kpi" @click="router.push('/report')">
        <div class="lb">报告待生成</div>
        <div class="num" style="color:#8a5a28">{{ board.reportPending }}</div>
        <div class="foot">内勤工作量与风险</div>
      </div>
    </div>

    <div class="ship-split" style="flex:0 0 220px">
      <div class="ship-box">
        <h4>各客户发货占比（本月）</h4>
        <div class="ship-bars">
          <div class="ship-bar" v-for="b in board.custBars" :key="b.name">
            <b>{{ b.qty }}</b>
            <div class="b" :style="{ height: barH(b.qty) }"></div>
            <span>{{ b.name }}</span>
          </div>
        </div>
      </div>
      <div class="ship-box">
        <h4>报告生成进度</h4>
        <div style="padding:12px">
          <div v-for="p in board.rptProg" :key="p.type" style="margin-bottom:12px">
            <div style="display:flex;justify-content:space-between"><span>{{ p.type }}</span><b>{{ p.done }} / {{ p.total }}</b></div>
            <div class="ship-prog" :class="{ o: p.done < p.total }"><i :style="{ width: pct(p.done, p.total) }"></i></div>
          </div>
          <div class="ship-hint warn">{{ board.reportPending }} 份待生成，点报告生成中心处理。</div>
        </div>
      </div>
    </div>

    <div class="ship-box" style="flex:1">
      <h4>订单明细（行级进度） <span class="ar">订单数量 / 已发数量 / 待发数量</span></h4>
      <div class="ship-tbl" style="border:0">
        <table>
          <thead>
            <tr>
              <th>订单号</th><th>客户</th><th>图号</th><th>名称</th>
              <th>订单数</th><th>已发</th><th>待发</th><th>进度</th><th>交期</th><th>状态</th><th>报告</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in board.rows" :key="row.lineId">
              <td class="ship-mono">{{ row.orderNo }}</td>
              <td>{{ row.custName }}</td>
              <td class="ship-mono">{{ row.dwgNo }}</td>
              <td>{{ row.name }}</td>
              <td class="ship-right">{{ row.qty }}</td>
              <td class="ship-right">{{ row.sentQty }}</td>
              <td class="ship-right">{{ row.pendingQty }}</td>
              <td><div class="ship-prog" style="width:80px" :class="{ o: row.progress < 100 }"><i :style="{ width: row.progress + '%' }"></i></div></td>
              <td>
                {{ shortDue(row.dueDate) }}
                <span v-if="row.urgent" class="tag t-red">急</span>
                <span v-else-if="row.overdue" class="tag t-red">逾期</span>
              </td>
              <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
              <td><span class="tag" :class="stClass(row.reportStatus)">{{ row.reportStatus }}</span></td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </section>
</template>

<script setup>
import { onMounted, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { shipApi } from './api'
import { stClass } from './format'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const board = reactive({
  day: '2026-11-24',
  todayDue: 0,
  todaySent: 0,
  overdue: 0,
  inWork: 0,
  monthQty: 0,
  reportPending: 0,
  custBars: [],
  rptProg: [],
  rows: []
})

function barH(qty) {
  const max = Math.max(...board.custBars.map((b) => b.qty), 1)
  return Math.round((qty / max) * 72) + '%'
}

function pct(a, b) {
  if (!b) return '0%'
  return Math.round((a * 100) / b) + '%'
}

function shortDue(d) {
  return d ? d.slice(5) : '—'
}

async function load() {
  try {
    Object.assign(board, await shipApi.board({ day: '2026-11-24' }))
  } catch (e) {
    toast(e.message || '看板加载失败', 'warn')
  }
}

function exportCsv() {
  const head = ['订单号', '客户', '图号', '名称', '订单数', '已发', '待发', '进度', '交期', '状态']
  const body = board.rows.map((r) => [r.orderNo, r.custName, r.dwgNo, r.name, r.qty, r.sentQty, r.pendingQty, r.progress, r.dueDate, r.status].join(','))
  const blob = new Blob(['\ufeff' + [head.join(','), ...body].join('\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = '发货进度.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

onMounted(load)
</script>
