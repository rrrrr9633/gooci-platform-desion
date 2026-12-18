<template>
  <div class="qc-mask" @click.self="$emit('close')">
    <div class="qc-modal">
      <div class="ov-hd"><b>手工新建检验单</b></div>
      <div class="ov-bd">
        <div class="qc-hint" style="margin-bottom:12px">编号按当日流水生成。项目与标准区间按材质牌号 × 产品类型从库带出。</div>
        <div class="qc-form" style="grid-template-columns:1fr 1fr;padding:0">
          <div class="qc-fld"><label>图号</label><input v-model="form.dwgNo" placeholder="如 W1713.1"></div>
          <div class="qc-fld"><label>名称</label><input v-model="form.name"></div>
          <div class="qc-fld"><label>规格</label><input v-model="form.spec"></div>
          <div class="qc-fld"><label>批次</label><input v-model="form.batchNo"></div>
          <div class="qc-fld"><label>数量</label><input v-model.number="form.qty" type="number" min="1"></div>
          <div class="qc-fld">
            <label>检验类型</label>
            <select v-model="form.inspectType">
              <option v-for="t in types" :key="t" :value="t">{{ t }}</option>
            </select>
          </div>
          <div class="qc-fld">
            <label>产品类型</label>
            <select v-model="form.prodType">
              <option v-for="p in prodTypes" :key="p" :value="p">{{ p }}</option>
            </select>
          </div>
          <div class="qc-fld">
            <label>客户</label>
            <select v-model="form.custName">
              <option>哈汽</option>
              <option>东汽</option>
              <option>上汽</option>
              <option>北方重工</option>
              <option>辽阳机修</option>
            </select>
          </div>
          <div class="qc-fld">
            <label>材质</label>
            <select v-model="form.material">
              <option v-for="g in grades" :key="g" :value="g">{{ g }}</option>
              <option v-if="grades.length && !grades.includes(form.material)" :value="form.material">{{ form.material }}</option>
            </select>
          </div>
          <div class="qc-fld"><label>质检员</label><input v-model="form.inspector"></div>
          <div class="qc-fld"><label>要求完成</label><input type="date" v-model="form.dueDate"></div>
        </div>
      </div>
      <div class="ov-ft">
        <button class="qc-btn" @click="$emit('close')">取消</button>
        <button class="qc-btn primary" @click="ok">保存检验单</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { reactive } from 'vue'
import { qcApi } from './api'
import { toast } from '../../shell/ui/notice'

const props = defineProps({
  types: { type: Array, default: () => [] },
  grades: { type: Array, default: () => [] },
  prodTypes: { type: Array, default: () => ['螺栓', '螺母', '垫片'] }
})
const emit = defineEmits(['close', 'ok'])
const form = reactive({
  dwgNo: '',
  name: '',
  spec: '',
  batchNo: '',
  qty: 1,
  inspectType: props.types[0] || '力学性能(拉伸)',
  prodType: props.prodTypes[0] || '螺栓',
  custName: '哈汽',
  material: props.grades[0] || '35CrMoA',
  inspector: '陈质检',
  dueDate: '2026-11-24',
  source: '手工'
})

async function ok() {
  if (!form.dwgNo) {
    toast('请填写图号', 'warn')
    return
  }
  const row = await qcApi.create({ ...form })
  toast('检验单已保存为待检')
  emit('ok', row)
}
</script>
