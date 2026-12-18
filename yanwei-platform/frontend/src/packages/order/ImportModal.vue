<template>
  <div class="od-mask" @click.self="$emit('close')">
    <div class="od-modal">
      <div class="ov-hd"><b>拆表导入</b></div>
      <div class="ov-bd">
        <div class="od-hint" style="margin-bottom:12px">混写单元格拆成图号 / 规格 / 材质。低置信度标黄，可改完再入库，不阻断整单。</div>
        <div class="od-form" style="grid-template-columns:1fr 1fr 1fr;padding:0 0 12px">
          <div class="od-fld">
            <label>客户归档</label>
            <select v-model="custCode">
              <option v-for="c in options" :key="c.custCode" :value="c.custCode">{{ c.custName }}</option>
            </select>
          </div>
          <div class="od-fld"><label>合同号</label><input v-model="contractNo"></div>
          <div class="od-fld"><label>交货期</label><input type="date" v-model="dueDate"></div>
          <div class="od-fld" style="grid-column:1 / -1">
            <label>原始混写（一行一条）</label>
            <textarea v-model="raw" @blur="runParse"></textarea>
          </div>
        </div>
        <div class="od-tbl" style="max-height:280px">
          <table>
            <thead>
              <tr>
                <th>行</th><th>图号</th><th>名称</th><th>规格</th><th>材质</th><th>升级</th><th>热处理</th><th>置信度</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.lineNo" :class="{ dirty: (row.conf || 0) < 80 }">
                <td>{{ row.lineNo }}</td>
                <td><input class="od-mono" v-model="row.dwgNo" style="width:120px;height:26px"></td>
                <td><input v-model="row.name" style="width:90px;height:26px"></td>
                <td><input v-model="row.spec" style="width:90px;height:26px"></td>
                <td><input v-model="row.material" style="width:110px;height:26px"></td>
                <td><input v-model="row.upgradeMat" style="width:90px;height:26px"></td>
                <td><input v-model="row.heat" style="width:120px;height:26px"></td>
                <td><span class="conf" :class="row.conf >= 80 ? 'hi' : row.conf >= 60 ? 'mid' : 'lo'">{{ row.conf }}%</span></td>
              </tr>
              <tr v-if="!rows.length"><td colspan="8" class="empty">粘贴混写内容后自动拆分</td></tr>
            </tbody>
          </table>
        </div>
      </div>
      <div class="ov-ft">
        <button class="od-btn" @click="$emit('close')">取消</button>
        <button class="od-btn" @click="ok(true)">只导入确定项</button>
        <button class="od-btn primary" @click="ok(false)">确认导入</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { orderApi } from './api'
import { toast } from '../../shell/ui/notice'

const SAMPLE = `HC-5-1234-01 M100×6 25Cr2MoVA GB/T 3077 调质 HB241
螺栓M76×260 25Cr2Mo 或 25Cr2MoVA? GB3077
HC-5-1189-02 螺母 M100 25Cr2Mo1VA
阀杆 φ80×1200 1Cr11MoVA 升级 1Cr12MoVA 调质`

const emit = defineEmits(['close', 'ok'])
const options = ref([])
const custCode = ref('haqi')
const contractNo = ref('')
const dueDate = ref('2026-12-05')
const raw = ref(SAMPLE)
const rows = ref([])

async function runParse() {
  rows.value = await orderApi.parse(raw.value)
}

async function ok(onlySure) {
  const lines = onlySure ? rows.value.filter((r) => (r.conf || 0) >= 80) : rows.value
  if (!lines.length) {
    toast('没有可导入的行', 'warn')
    return
  }
  const c = options.value.find((x) => x.custCode === custCode.value)
  const row = await orderApi.create({
    custCode: custCode.value,
    realCust: c ? (c.fullName || c.custName) : '',
    contractNo: contractNo.value,
    dueDate: dueDate.value,
    orderDate: '2026-11-24',
    orderType: '正常订单',
    payStatus: '未收款',
    onlySure,
    lines
  })
  const skip = rows.value.length - (row.lines || []).length
  toast(skip ? `导入完成：成功 ${(row.lines || []).length} 条，待校验 ${skip} 条` : `导入完成：${(row.lines || []).length} 条已入库`)
  emit('ok', row)
}

onMounted(async () => {
  options.value = (await orderApi.customers()).filter((c) => c.custCode !== 'retail')
  await runParse()
})
</script>
