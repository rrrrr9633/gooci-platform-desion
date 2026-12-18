<template>
  <section class="ship-page" v-if="note">
    <div class="ship-hd">
      <h1>发货管理</h1>
      <span class="muted">按当日产出勾选订单行</span>
      <div class="sp">
        <button class="ship-btn" @click="router.push('/delivery-records')">发货记录</button>
        <button class="ship-btn" :disabled="locked" @click="save">保存</button>
        <button class="ship-btn primary" :disabled="locked" @click="askConfirm = true">确认发货</button>
      </div>
    </div>
    <div class="ship-hint">企业每天下午三点截止、按三点前产出做发货清单、当天发货。一张订单上百项、分批发货是常态。</div>

    <div class="ship-kv">
      <div><label>发货单号</label><b class="ship-mono">{{ note.shipNo }}</b></div>
      <div><label>客户</label><b>{{ note.custLabel }}</b></div>
      <div><label>发货日期</label><b>{{ note.shipDate }}</b></div>
      <div><label>状态</label><b><span class="tag" :class="stClass(note.status)">{{ note.status }}</span></b></div>
      <div><label>合计</label><b>{{ note.totalQty }} 件 · {{ note.dwgCount }} 个图号</b></div>
      <div class="sp">
        <button class="ship-btn" :disabled="locked" @click="openPick">＋ 选择订单行</button>
      </div>
    </div>

    <div class="ship-box" style="flex:1">
      <h4>发货明细 <span class="ar">本次发货默认带出待发数量，可修改 · 同一图号不同批次分行显示</span></h4>
      <div class="ship-tbl" style="border:0">
        <table>
          <thead>
            <tr>
              <th>订单号 / 行</th><th>图号</th><th>规格</th><th>材质</th>
              <th>订单数</th><th>已发</th><th>本次发货</th><th>批次</th><th>检验单</th><th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in note.lines" :key="row.id">
              <td class="ship-mono">{{ row.orderNo }} / {{ row.lineNo }}</td>
              <td class="ship-mono">{{ row.dwgNo }}</td>
              <td>{{ row.spec }}</td>
              <td>{{ row.material }}</td>
              <td class="ship-right">{{ row.qty }}</td>
              <td class="ship-right">{{ row.sentQty }}</td>
              <td>
                <input type="number" min="0" :max="row.pendingQty" v-model.number="row.thisQty" :readonly="locked">
              </td>
              <td class="ship-mono">{{ row.batchNo }}</td>
              <td><span class="tag" :class="stClass(row.qcStatus)">{{ qcTag(row.qcTaskNo, row.qcStatus) }}</span></td>
              <td>
                <span v-if="!locked" class="ship-link red" @click="remove(row)">移除</span>
              </td>
            </tr>
            <tr v-if="!note.lines.length">
              <td colspan="10" class="empty">尚未勾选订单行</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="ship-split">
      <div class="ship-box">
        <h4>报告清单 <span class="ar">勾选后显示将生成的报告</span></h4>
        <div class="ship-form" style="grid-template-columns:1fr;gap:8px">
          <label class="chk"><input type="checkbox" v-model="note.needCert" :disabled="locked"> 合格证 <span class="muted">将用 {{ note.certTpl || '—' }}</span></label>
          <label class="chk"><input type="checkbox" v-model="note.needQc" :disabled="locked"> 质量检验报告 <span class="muted">将用 {{ note.qcTpl || '—' }}</span></label>
          <label class="chk"><input type="checkbox" v-model="note.needMat" :disabled="locked"> 材质单 <span class="muted">将用 {{ note.matTpl || '—' }}</span></label>
        </div>
        <div class="muted" style="padding:0 12px 12px">{{ note.preview }}</div>
      </div>
      <div class="ship-box">
        <h4>物流信息</h4>
        <div class="ship-form">
          <div class="ship-fld">
            <label>物流方式</label>
            <select v-model="note.logistics" :disabled="locked">
              <option>德邦物流</option>
              <option>顺丰</option>
              <option>自提</option>
            </select>
          </div>
          <div class="ship-fld"><label>运单号</label><input v-model="note.waybill" :readonly="locked"></div>
          <div class="ship-fld"><label>收货人</label><input v-model="note.receiver" :readonly="locked"></div>
          <div class="ship-fld"><label>收货地址</label><input v-model="note.addr" :readonly="locked"></div>
        </div>
      </div>
    </div>

    <div class="ship-foot">
      <button class="ship-btn primary" :disabled="locked" @click="doFit">齐套校验</button>
      <button class="ship-btn" :disabled="locked" @click="genRpt">生成报告</button>
      <button class="ship-btn" @click="router.push('/report')">报告生成中心</button>
      <span class="muted" style="margin-left:auto">确认发货前必须通过齐套校验 · 已发货后不允许改数量</span>
    </div>

    <div v-if="pickOn" class="ship-mask" @click.self="pickOn = false">
      <div class="ship-modal">
        <div class="ov-hd"><b>选择订单行 · 可发明细</b></div>
        <div class="ov-bd">
          <div class="ship-hint" style="margin-bottom:10px">弹窗内按客户、订单、图号筛选。已发完的行置灰。</div>
          <div class="ship-filter" style="padding:0 0 10px;border:0">
            <input class="ship-w220" v-model="pickKw" placeholder="订单 / 图号" @keyup.enter="loadPick">
            <button class="ship-btn primary" @click="loadPick">检索</button>
          </div>
          <div class="ship-tbl" style="max-height:360px">
            <table>
              <thead>
                <tr><th></th><th>订单号</th><th>图号</th><th>名称</th><th>订单数</th><th>已发</th><th>可发</th></tr>
              </thead>
              <tbody>
                <tr v-for="row in pickRows" :key="row.lineId" :style="{ opacity: row.done ? 0.45 : 1 }">
                  <td><input type="checkbox" :disabled="row.done" v-model="picked" :value="row.lineId"></td>
                  <td class="ship-mono">{{ row.orderNo }}</td>
                  <td class="ship-mono">{{ row.dwgNo }}</td>
                  <td>{{ row.name }}</td>
                  <td class="ship-right">{{ row.qty }}</td>
                  <td class="ship-right">{{ row.sentQty }}</td>
                  <td class="ship-right">{{ row.done ? '0（已发完）' : row.pendingQty }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
        <div class="ov-ft">
          <button class="ship-btn" @click="pickOn = false">取消</button>
          <button class="ship-btn primary" @click="bring">带入所选</button>
        </div>
      </div>
    </div>

    <div v-if="fit" class="ship-mask" @click.self="fit = null">
      <div class="ship-modal" style="width:min(640px,94vw)">
        <div class="ov-hd"><b>齐套校验结果 · {{ note.shipNo }}</b></div>
        <div class="ov-bd">
          <div class="ship-hint warn" style="margin-bottom:10px">校验项：数量是否超出未发数量 / 检验单是否齐全且已生效 / 报告模板是否已选 / 客户资料是否完整</div>
          <table style="width:100%;border-collapse:collapse;font-size:12px">
            <thead><tr><th style="text-align:left;padding:6px">校验项</th><th style="text-align:left;padding:6px">结果</th><th style="text-align:left;padding:6px">说明</th></tr></thead>
            <tbody>
              <tr v-for="it in fit.items" :key="it.name">
                <td style="padding:6px">{{ it.name }}</td>
                <td style="padding:6px"><span class="tag" :class="it.ok ? 't-green' : 't-red'">{{ it.ok ? '通过' : '未通过' }}</span></td>
                <td style="padding:6px">{{ it.detail }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="ov-ft">
          <button class="ship-btn" @click="fit = null">返回</button>
          <button class="ship-btn" @click="router.push('/inspection'); fit = null">补齐检验单</button>
          <button class="ship-btn primary" @click="fit = null">暂存继续</button>
        </div>
      </div>
    </div>

    <div v-if="askConfirm" class="ship-mask" @click.self="askConfirm = false">
      <div class="ship-modal" style="width:min(480px,94vw)">
        <div class="ov-hd"><b>确认发货 · 二次确认</b></div>
        <div class="ov-bd">
          <div class="ship-hint warn" style="margin-bottom:10px">确认后锁定发货单并回写订单进度，数量不可再修改。</div>
          <p>发货单：<b class="ship-mono">{{ note.shipNo }}</b><br>明细：{{ note.dwgCount }} 个图号 / {{ note.totalQty }} 件<br>客户：{{ note.custLabel }}</p>
        </div>
        <div class="ov-ft">
          <button class="ship-btn" @click="askConfirm = false">取消</button>
          <button class="ship-btn primary" @click="doConfirm">确认发货</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { shipApi } from './api'
import { qcTag, stClass } from './format'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const note = ref(null)
const pickOn = ref(false)
const pickKw = ref('')
const pickRows = ref([])
const picked = ref([])
const fit = ref(null)
const askConfirm = ref(false)
const locked = computed(() => note.value?.status === '已发货')

function apply(row) {
  note.value = row
}

async function load() {
  try {
    apply(await shipApi.draft())
  } catch (e) {
    toast(e.message || '发货单加载失败', 'warn')
  }
}

function payload() {
  const n = note.value
  return {
    logistics: n.logistics,
    waybill: n.waybill,
    receiver: n.receiver,
    addr: n.addr,
    needCert: n.needCert,
    needQc: n.needQc,
    needMat: n.needMat,
    lines: (n.lines || []).map((l) => ({ id: l.id, thisQty: l.thisQty, batchNo: l.batchNo }))
  }
}

async function save() {
  apply(await shipApi.save(payload()))
  toast('发货单草稿已保存')
}

async function openPick() {
  pickOn.value = true
  await loadPick()
}

async function loadPick() {
  pickRows.value = await shipApi.pickLines({ kw: pickKw.value })
  picked.value = pickRows.value.filter((r) => r.picked && !r.done).map((r) => r.lineId)
}

async function bring() {
  apply(await shipApi.addLines(picked.value))
  pickOn.value = false
  toast('已带入可发明细')
}

async function remove(row) {
  apply(await shipApi.removeLine(row.id))
}

async function doFit() {
  await shipApi.save(payload())
  fit.value = await shipApi.fit()
}

async function genRpt() {
  await shipApi.save(payload())
  apply(await shipApi.genDraftReports())
  toast('随货报告已写入报告中心')
}

async function doConfirm() {
  await shipApi.save(payload())
  const check = await shipApi.fit()
  if (!check.ok) {
    askConfirm.value = false
    fit.value = check
    toast('齐套未通过，不能确认发货', 'warn')
    return
  }
  apply(await shipApi.confirm())
  askConfirm.value = false
  toast('发货已确认，订单进度已回写')
}

onMounted(load)
</script>
