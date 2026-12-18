<template>
  <section class="ship-page">
    <div class="ship-hd">
      <h1>报告生成中心</h1>
      <span class="muted">合格证 / 检验报告 / 材质单</span>
      <div class="sp">
        <button class="ship-btn" @click="router.push('/template')">模板设计器</button>
      </div>
    </div>
    <div class="ship-hint">报告编号：产品/客户代码 + 发货日期(YYMMDD) + 当日流水号。唯一且不可修改复用。</div>

    <div class="ship-3">
      <div class="ship-box">
        <h4>待生成清单</h4>
        <div class="ship-tree">
          <div
            v-for="n in tree"
            :key="n.code"
            class="ship-tn"
            :class="{ on: filter === n.code }"
            @click="filter = n.code"
          >
            {{ n.name }} <span class="c">{{ n.qty }}</span>
          </div>
          <div class="muted" style="margin-top:8px">一个明细可挂多份报告。小件可标记「无需报告」。</div>
        </div>
      </div>

      <div class="ship-box">
        <h4>报告清单 <span class="ar"><span class="tag t-orange">{{ pending }} 份待生成</span></span></h4>
        <div class="ship-tbl" style="border:0;border-bottom:1px solid #eeeae2">
          <table>
            <thead>
              <tr>
                <th><input type="checkbox" :checked="allOn" @change="toggleAll"></th>
                <th>图号 / 名称</th><th>报告类型</th><th>模板</th><th>编号</th><th>状态</th><th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in shown" :key="row.id" @click="preview = row">
                <td><input type="checkbox" :disabled="row.status !== '待生成'" :value="row.id" v-model="picked"></td>
                <td>
                  <div class="ship-mono">{{ row.dwgNo }}</div>
                  <div class="muted">{{ row.name }}</div>
                </td>
                <td>{{ row.rptType }}</td>
                <td class="muted">{{ row.template }}</td>
                <td class="ship-mono">{{ row.rptNo }}</td>
                <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
                <td>
                  <span class="ship-link" @click.stop="row.status === '待生成' ? genOne(row) : setPreview(row)">
                    {{ row.status === '待生成' ? '生成' : '预览' }}
                  </span>
                </td>
              </tr>
              <tr v-if="!shown.length"><td colspan="7" class="empty">暂无报告</td></tr>
            </tbody>
          </table>
        </div>
        <div class="ship-foot" style="border:0">
          <button class="ship-btn primary" @click="genPicked">生成选中</button>
          <button class="ship-btn" @click="genAll">生成全部</button>
          <button class="ship-btn" @click="printSel(false)">A4 批量打印</button>
          <button class="ship-btn" @click="printSel(true)">针式套打</button>
        </div>
      </div>

      <div class="ship-box">
        <h4>报告实时预览</h4>
        <div class="ship-paper">
          <div class="ship-sheet" v-if="preview">
            <div class="co">沈阳市延伟电力设备配件有限公司</div>
            <div class="sub">{{ preview.rptType === '材质单' ? '材 质 单' : preview.rptType === '质量检验报告' ? '质 量 检 验 报 告' : '产 品 合 格 证' }}</div>
            <div class="meta">
              产品名称：{{ preview.name }}<br>
              图号：{{ preview.dwgNo }}<br>
              规格：{{ preview.spec }}<br>
              材质：{{ preview.material }}<br>
              批次：{{ preview.batchNo }}<br>
              数量：{{ preview.qty }} 件<br>
              编号：{{ preview.rptNo }}
            </div>
            <div style="margin-top:10px;font-size:11px">结论：<b style="color:#2f6b45">本产品经检验合格，准予出厂。</b></div>
            <div class="stamp">合格</div>
            <div class="wm">延伟电力 · {{ preview.operator }} · {{ preview.shipNo }}</div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { shipApi } from './api'
import { stClass } from './format'
import { printReports } from './printSheet'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const tree = ref([])
const rows = ref([])
const pending = ref(0)
const picked = ref([])
const preview = ref(null)
const filter = ref('all')

const shown = computed(() => {
  if (filter.value === 'all' || !filter.value) return rows.value
  return rows.value.filter((r) => r.custName === filter.value || r.orderNo === filter.value)
})
const allOn = computed(() => shown.value.filter((r) => r.status === '待生成').every((r) => picked.value.includes(r.id)) && picked.value.length > 0)

function apply(board) {
  tree.value = board.tree || []
  rows.value = board.rows || []
  pending.value = board.pendingQty || 0
  preview.value = board.preview || rows.value[0] || null
  picked.value = rows.value.filter((r) => r.status === '待生成').map((r) => r.id)
}

async function load() {
  try {
    apply(await shipApi.reports())
  } catch (e) {
    toast(e.message || '报告清单加载失败', 'warn')
  }
}

function toggleAll(e) {
  const wait = shown.value.filter((r) => r.status === '待生成').map((r) => r.id)
  picked.value = e.target.checked ? wait : []
}

function setPreview(row) {
  preview.value = row
}

async function genPicked() {
  apply(await shipApi.generate(picked.value))
  toast('选中报告已生成')
}

async function genAll() {
  apply(await shipApi.generate([]))
  toast('全部待生成报告已入库')
}

async function genOne(row) {
  apply(await shipApi.generate([row.id]))
  toast(row.rptNo + ' 已生成')
}

function printSel(dot) {
  const list = rows.value.filter((r) => picked.value.includes(r.id) || r.status !== '待生成')
  printReports(list.length ? list : rows.value, false)
  toast(dot ? '针式套打已提交本机打印' : 'A4 批量打印已提交本机打印')
}

onMounted(load)
</script>
