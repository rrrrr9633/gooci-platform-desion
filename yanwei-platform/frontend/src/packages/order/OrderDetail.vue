<template>
  <section class="od-page" v-if="order">
    <div class="od-hd">
      <h1>订单详情</h1>
      <span class="muted">{{ order.orderNo }}</span>
      <div class="sp">
        <button class="od-btn" @click="router.push('/orders')">返回列表</button>
      </div>
    </div>

    <div class="od-kv">
      <div><label>订单号</label><b class="od-mono">{{ order.orderNo }}</b></div>
      <div><label>客户</label><b>{{ order.realCust }}</b></div>
      <div><label>状态</label><b><span class="tag" :class="stClass(order.status)">{{ order.status }}</span></b></div>
      <div v-if="order.urgent"><label>急单</label><b><span class="tag t-red">急单</span></b></div>
      <div><label>交期</label><b>{{ order.dueDate }}</b></div>
      <div><label>回款</label><b><span class="tag" :class="payClass(order.payStatus)">{{ order.payStatus }}</span></b></div>
      <div><label>整体进度</label><b>{{ order.progress || 0 }}%</b></div>
    </div>

    <div class="od-scroll">
      <div class="od-box">
        <h4>基本信息 <span class="ar">{{ editing ? '编辑中' : '只读' }}</span></h4>
        <div class="od-form">
          <div class="od-fld"><label>客户</label><input :value="order.realCust" readonly></div>
          <div class="od-fld"><label>合同号</label><input v-model="form.contractNo" :readonly="!editing"></div>
          <div class="od-fld"><label>客户订单号</label><input v-model="form.custPo" :readonly="!editing"></div>
          <div class="od-fld"><label>下单日期</label><input type="date" v-model="form.orderDate" :readonly="!editing"></div>
          <div class="od-fld"><label>交货期</label><input type="date" v-model="form.dueDate" :readonly="!editing"></div>
          <div class="od-fld"><label>发货地址</label><input v-model="form.addr" :readonly="!editing"></div>
        </div>
      </div>

      <div class="od-box" style="flex:1">
        <h4>订单明细 <span class="ar">投产/发货后仍可追加配件</span></h4>
        <div class="od-tbl" style="border:none;flex:1">
          <table>
            <thead>
              <tr>
                <th>行</th><th>图号</th><th>名称</th><th>规格</th><th>原材质</th><th>升级材质</th>
                <th>硬度/热处理</th><th>数量</th><th>交期</th><th>图纸版本</th><th>已发/待发</th><th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="line in order.lines" :key="line.id">
                <td>{{ line.lineNo }}</td>
                <td class="od-mono">{{ line.dwgNo }}</td>
                <td>{{ line.name }}</td>
                <td>{{ line.spec }}</td>
                <td>{{ line.material }}</td>
                <td>
                  <span v-if="line.upgradeMat" class="tag t-orange">{{ line.upgradeMat }}</span>
                  <span v-else class="muted">—</span>
                </td>
                <td class="muted">{{ line.heat || '—' }}</td>
                <td class="od-right">{{ line.qty }}</td>
                <td>{{ (line.dueDate || '').slice(5) }}</td>
                <td><span class="tag" :class="dwgClass(line.dwgState)">{{ line.dwgVer }} / {{ line.dwgState }}</span></td>
                <td>{{ line.sentQty }} / {{ line.pendingQty }}</td>
                <td>
                  <div class="od-ops">
                    <span class="od-link" @click="router.push('/draw-fill')">填尺寸</span>
                    <span class="od-link" @click="router.push('/archive')">图纸</span>
                    <span class="od-link red" @click="delLine(line)">删行</span>
                  </div>
                </td>
              </tr>
              <tr v-if="!order.lines?.length"><td colspan="12" class="empty">暂无明细</td></tr>
            </tbody>
          </table>
        </div>
        <div class="od-footbar">
          <button class="od-btn primary" @click="lineOn = true">追加配件明细</button>
          <button class="od-btn" @click="router.push('/draw-fill')">按规格生成填参图纸</button>
        </div>
      </div>

      <div class="od-box">
        <h4>发货记录（按时间倒序）</h4>
        <div class="od-tbl" style="border:none">
          <table>
            <thead>
              <tr><th>发货单号</th><th>日期</th><th>数量</th><th>物流</th><th>收货人</th><th>状态</th><th>操作</th></tr>
            </thead>
            <tbody>
              <tr v-for="s in order.ships" :key="s.id">
                <td class="od-mono">{{ s.shipNo }}</td>
                <td>{{ s.shipDate }}</td>
                <td>{{ s.qty }} 件</td>
                <td>{{ s.logistics }}</td>
                <td>{{ s.receiver }}</td>
                <td><span class="tag t-green">{{ s.status }}</span></td>
                <td><span class="od-link" @click="router.push('/delivery-records')">查看</span></td>
              </tr>
              <tr v-if="!order.ships?.length"><td colspan="7" class="empty">暂无发货记录</td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <div class="od-footbar">
      <button class="od-btn" @click="toggleEdit">{{ editing ? '保存' : '编辑' }}</button>
      <button class="od-btn" @click="lineOn = true">追加明细</button>
      <button class="od-btn" @click="payOn = true">标记回款</button>
      <button class="od-btn" @click="issue">审核 / 下达生产</button>
      <button class="od-btn primary" @click="router.push('/draw-fill')">填尺寸图纸</button>
      <button class="od-btn" @click="router.push('/delivery')">发货</button>
      <button class="od-btn" @click="router.push('/report')">生成报告</button>
      <button class="od-btn" @click="closeOrder">关闭订单</button>
    </div>

    <div v-if="payOn" class="od-mask" @click.self="payOn = false">
      <div class="od-modal sm">
        <div class="ov-hd"><b>标记回款</b></div>
        <div class="ov-bd">
          <div class="od-fld">
            <label>回款状态</label>
            <select v-model="payStatus">
              <option>未收款</option>
              <option>部分回款</option>
              <option>已结清</option>
            </select>
          </div>
        </div>
        <div class="ov-ft">
          <button class="od-btn" @click="payOn = false">取消</button>
          <button class="od-btn primary" @click="savePay">保存</button>
        </div>
      </div>
    </div>

    <div v-if="lineOn" class="od-mask" @click.self="lineOn = false">
      <div class="od-modal sm">
        <div class="ov-hd"><b>追加配件明细</b></div>
        <div class="ov-bd">
          <div class="od-form" style="grid-template-columns:1fr 1fr;padding:0">
            <div class="od-fld"><label>图号</label><input v-model="newLine.dwgNo"></div>
            <div class="od-fld"><label>名称</label><input v-model="newLine.name"></div>
            <div class="od-fld"><label>规格</label><input v-model="newLine.spec"></div>
            <div class="od-fld"><label>材质</label><input v-model="newLine.material"></div>
            <div class="od-fld"><label>数量</label><input type="number" min="1" v-model.number="newLine.qty"></div>
            <div class="od-fld"><label>行交期</label><input type="date" v-model="newLine.dueDate"></div>
          </div>
        </div>
        <div class="ov-ft">
          <button class="od-btn" @click="lineOn = false">取消</button>
          <button class="od-btn primary" @click="addLine">追加</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { orderApi } from './api'
import { dwgClass, payClass, stClass } from './format'
import { toast } from '../../shell/ui/notice'
import { setTabTitle } from '../../shell/workspace'

const route = useRoute()
const router = useRouter()
const order = ref(null)
const editing = ref(false)
const payOn = ref(false)
const lineOn = ref(false)
const payStatus = ref('部分回款')
const form = reactive({ contractNo: '', custPo: '', orderDate: '', dueDate: '', addr: '' })
const newLine = reactive({ dwgNo: '', name: '', spec: '', material: '', qty: 1, dueDate: '' })

watch(() => route.params.id, load, { immediate: true })

async function load() {
  const id = route.params.id
  if (!id) return
  try {
    const row = await orderApi.one(id)
    order.value = row
    if (!row) return
    setTabTitle('order-detail', row.orderNo)
    form.contractNo = row.contractNo || ''
    form.custPo = row.custPo || ''
    form.orderDate = row.orderDate || ''
    form.dueDate = row.dueDate || ''
    form.addr = row.addr || ''
    payStatus.value = row.payStatus
    editing.value = false
  } catch (e) {
    toast(e.message || '订单不存在', 'warn')
  }
}

async function toggleEdit() {
  if (!editing.value) {
    editing.value = true
    return
  }
  order.value = await orderApi.update(order.value.id, { ...form })
  editing.value = false
  toast('订单已保存')
}

async function savePay() {
  order.value = await orderApi.pay(order.value.id, payStatus.value)
  payOn.value = false
  toast('回款状态已更新')
}

async function issue() {
  order.value = await orderApi.issue(order.value.id)
  toast('订单已审核通过并下达生产')
}

async function closeOrder() {
  order.value = await orderApi.close(order.value.id)
  toast('订单已关闭')
}

async function addLine() {
  if (!newLine.dwgNo) {
    toast('请填写图号', 'warn')
    return
  }
  order.value = await orderApi.addLine(order.value.id, { ...newLine })
  lineOn.value = false
  toast('已追加配件，行交期可单独改')
}

async function delLine(line) {
  order.value = await orderApi.removeLine(order.value.id, line.id)
  toast('已从本单删除该行', 'warn')
}
</script>
