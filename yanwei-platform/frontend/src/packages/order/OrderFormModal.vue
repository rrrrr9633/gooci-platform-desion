<template>
  <div class="od-mask" @click.self="$emit('close')">
    <div class="od-modal sm">
      <div class="ov-hd"><b>新建订单</b></div>
      <div class="ov-bd">
        <div class="od-hint" style="margin-bottom:12px">编号按客户简称+年月+流水生成。散户请选「散户」下的真实客户，或选散户并填写真实客户名。</div>
        <div class="od-form" style="grid-template-columns:1fr 1fr;padding:0">
          <div class="od-fld">
            <label>客户归档</label>
            <select v-model="form.custCode">
              <option v-for="c in options" :key="c.custCode" :value="c.custCode">{{ c.custName }}{{ c.parentCode ? '' : '' }}</option>
            </select>
          </div>
          <div class="od-fld"><label>真实客户名</label><input v-model="form.realCust" placeholder="散户必填"></div>
          <div class="od-fld"><label>合同号</label><input v-model="form.contractNo"></div>
          <div class="od-fld">
            <label>订单类型</label>
            <select v-model="form.orderType">
              <option>正常订单</option>
              <option>急单</option>
              <option>备品备件</option>
              <option>修复件</option>
            </select>
          </div>
          <div class="od-fld"><label>下单日期</label><input type="date" v-model="form.orderDate"></div>
          <div class="od-fld"><label>交货期</label><input type="date" v-model="form.dueDate"></div>
          <div class="od-fld">
            <label>回款状态</label>
            <select v-model="form.payStatus">
              <option>未收款</option>
              <option>部分回款</option>
              <option>已结清</option>
            </select>
          </div>
          <div class="od-fld"><label>金额</label><input v-model.number="form.amount" type="number" min="0"></div>
          <div class="od-fld"><label>图号</label><input v-model="line.dwgNo" placeholder="如 W1713.1"></div>
          <div class="od-fld"><label>名称</label><input v-model="line.name"></div>
          <div class="od-fld"><label>规格</label><input v-model="line.spec"></div>
          <div class="od-fld"><label>材质</label><input v-model="line.material"></div>
          <div class="od-fld"><label>数量</label><input v-model.number="line.qty" type="number" min="1"></div>
          <div class="od-fld"><label>行交期</label><input type="date" v-model="line.dueDate"></div>
        </div>
      </div>
      <div class="ov-ft">
        <button class="od-btn" @click="$emit('close')">取消</button>
        <button class="od-btn primary" @click="ok">保存订单</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { orderApi } from './api'
import { toast } from '../../shell/ui/notice'

const props = defineProps({ custCode: { type: String, default: '' } })
const emit = defineEmits(['close', 'ok'])
const options = ref([])
const form = reactive({
  custCode: props.custCode || 'haqi',
  realCust: '',
  contractNo: '',
  orderType: '正常订单',
  orderDate: '2026-11-24',
  dueDate: '2026-12-05',
  payStatus: '未收款',
  amount: 0,
  urgent: 0
})
const line = reactive({ dwgNo: '', name: '', spec: '', material: '', qty: 1, dueDate: '2026-12-05' })

watch(() => form.custCode, syncReal)
watch(() => form.orderType, (t) => { form.urgent = t === '急单' ? 1 : 0 })

function syncReal() {
  const c = options.value.find((x) => x.custCode === form.custCode)
  if (!c) return
  if (c.parentCode === 'retail') form.realCust = c.custName
  else form.realCust = c.fullName || c.custName
}

async function ok() {
  if (!form.custCode) {
    toast('请选择客户', 'warn')
    return
  }
  const body = { ...form, lines: [] }
  if (line.dwgNo) body.lines.push({ ...line })
  const row = await orderApi.create(body)
  toast('订单已保存为待确认，并归档到对应客户')
  emit('ok', row)
}

onMounted(async () => {
  options.value = (await orderApi.customers()).filter((c) => c.custCode !== 'retail')
  if (props.custCode === 'retail') {
    const first = options.value.find((c) => c.parentCode === 'retail')
    if (first) form.custCode = first.custCode
  } else if (props.custCode) form.custCode = props.custCode
  syncReal()
})
</script>
