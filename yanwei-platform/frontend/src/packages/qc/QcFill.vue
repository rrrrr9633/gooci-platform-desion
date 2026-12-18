<template>
  <section class="qc-page" v-if="task">
    <div class="qc-hd">
      <h1>{{ task.status === '待审核' ? '检验单审核' : '检验单填报' }}</h1>
      <span class="muted">{{ task.inspectType }} · {{ task.taskNo }} · {{ task.material }} / {{ task.name }} / {{ task.stdRef }}</span>
      <div class="sp">
        <button class="qc-btn" @click="router.push('/inspection')">返回任务</button>
      </div>
    </div>

    <div class="qc-kv">
      <div><label>检验单号</label><b class="qc-mono">{{ task.taskNo }}</b></div>
      <div><label>状态</label><b><span class="tag" :class="stClass(task.status)">{{ task.status }}</span></b></div>
      <div><label>图号</label><b class="qc-mono">{{ task.dwgNo }}</b></div>
      <div><label>模板</label><b>{{ task.inspectType }}</b></div>
      <div><label>批次</label><b>{{ task.batchNo }}</b></div>
      <div><label>数量</label><b>{{ task.qty }} 件</b></div>
      <div class="sp">
        <template v-if="task.status === '待审核'">
          <button class="qc-btn primary" @click="approve">审核通过 · {{ identity.name }}</button>
          <button class="qc-btn" @click="reject">退回填报</button>
          <button class="qc-btn" @click="voidTask">作废</button>
        </template>
        <template v-else>
          <button class="qc-btn" :disabled="ro" @click="save">保存草稿</button>
          <button class="qc-btn primary" :disabled="ro" @click="gen('all')">生成数据</button>
          <button class="qc-btn" :disabled="ro" @click="submit">提交审核</button>
          <button class="qc-btn" :disabled="ro" @click="voidTask">作废</button>
        </template>
        <button class="qc-btn" @click="print">打印</button>
      </div>
    </div>

    <div class="qc-fill">
      <div class="qc-scroll">
        <div class="qc-box">
          <h4>基本信息 <span class="ar">由任务带出 · 灰底只读</span></h4>
          <div class="qc-form">
            <div class="qc-fld"><label>图号</label><input :value="task.dwgNo" readonly></div>
            <div class="qc-fld"><label>名称</label><input :value="task.name" readonly></div>
            <div class="qc-fld"><label>规格</label><input :value="task.spec" readonly></div>
            <div class="qc-fld"><label>材质</label><input :value="task.material" readonly></div>
            <div class="qc-fld"><label>执行标准</label><input :value="task.stdRef" readonly></div>
            <div class="qc-fld"><label>批次号</label><input :value="task.batchNo" readonly></div>
          </div>
        </div>

        <div class="qc-box">
          <h4>检验条件</h4>
          <div class="qc-form">
            <div class="qc-fld"><label>检验设备</label><input v-model="form.equipment" :readonly="ro"></div>
            <div class="qc-fld"><label>环境温度 ℃</label><input v-model="form.temperature" :readonly="ro"></div>
            <div class="qc-fld"><label>相对湿度 %</label><input v-model="form.humidity" :readonly="ro"></div>
            <div class="qc-fld"><label>检验员</label><input v-model="form.inspector" :readonly="ro"></div>
            <div class="qc-fld"><label>检验日期</label><input type="date" v-model="form.inspectDate" :readonly="ro"></div>
          </div>
        </div>

        <div class="qc-box qc-grow">
          <h4>检验项目 <span class="ar">实测值支持生成 / 锁定 / 重算 · 按区间居中、不贴边</span></h4>
          <div class="qc-tbl qc-items" style="border:none">
            <table>
              <colgroup>
                <col class="c-name">
                <col class="c-std">
                <col class="c-unit">
                <col class="c-val">
                <col class="c-val">
                <col class="c-val">
                <col class="c-judge">
                <col class="c-op">
              </colgroup>
              <thead>
                <tr>
                  <th>检验项目</th>
                  <th>标准区间</th>
                  <th>单位</th>
                  <th>实测值1 <span class="qc-link" @click="gen('col', 1)">重算</span></th>
                  <th>实测值2 <span class="qc-link" @click="gen('col', 2)">重算</span></th>
                  <th>实测值3 <span class="qc-link" @click="gen('col', 3)">重算</span></th>
                  <th>判定</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="it in items" :key="it.id">
                  <td>
                    <b>{{ it.itemName }}</b>
                    <div class="muted">{{ it.stdRef }}</div>
                  </td>
                  <td class="qc-mono">{{ it.stdText }}</td>
                  <td>{{ it.unit }}</td>
                  <td>
                    <div class="qc-val">
                      <input v-model="it.v1" :readonly="ro || it.lock1">
                      <button class="qc-lk" :class="{ on: it.lock1 }" :disabled="ro" @click="it.lock1 = !it.lock1">{{ it.lock1 ? '已锁' : '锁' }}</button>
                    </div>
                  </td>
                  <td>
                    <div class="qc-val">
                      <input v-model="it.v2" :readonly="ro || it.lock2">
                      <button class="qc-lk" :class="{ on: it.lock2 }" :disabled="ro" @click="it.lock2 = !it.lock2">{{ it.lock2 ? '已锁' : '锁' }}</button>
                    </div>
                  </td>
                  <td>
                    <div class="qc-val">
                      <input v-model="it.v3" :readonly="ro || it.lock3">
                      <button class="qc-lk" :class="{ on: it.lock3 }" :disabled="ro" @click="it.lock3 = !it.lock3">{{ it.lock3 ? '已锁' : '锁' }}</button>
                    </div>
                  </td>
                  <td><span class="tag" :class="judgeClass(it.judge)">{{ it.judge }}</span></td>
                  <td><span class="qc-link" @click="gen('row', null, it.id)">重算本行</span></td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div class="qc-box">
          <h4>结论与签字</h4>
          <div class="qc-form">
            <div class="qc-fld"><label>检验结论</label><input :value="task.conclusion" readonly></div>
            <div class="qc-fld"><label>不合格说明 / 处理意见</label><input v-model="form.note" :readonly="ro" placeholder="超差时填写"></div>
            <div class="qc-fld"><label>检验员</label><input :value="form.inspector" readonly></div>
            <div class="qc-fld"><label>审核人（质检主管）</label><input :value="task.status === '待审核' ? (identity.name + '（当前登录，待签）') : (task.approver || '待审核')" readonly></div>
          </div>
        </div>
      </div>

      <div class="qc-side">
        <div class="qc-box" style="flex:1">
          <h4>报告预览</h4>
          <div class="qc-paper">
            <div class="qc-sheet">
              <div class="co">沈阳市延伟电力设备配件有限公司<br>质量检验报告</div>
              <div class="meta">报告编号：{{ task.reportNo }}　图号：{{ task.dwgNo }}　材质：{{ task.material }}</div>
              <table>
                <tbody>
                <tr v-for="it in items.slice(0, 4)" :key="'p' + it.id">
                  <td>{{ it.itemName }}</td>
                  <td>{{ it.v1 || '—' }} {{ it.unit }}</td>
                </tr>
                <tr>
                  <td>结论</td>
                  <td>{{ task.conclusion }}</td>
                </tr>
                </tbody>
              </table>
              <div class="stamp">{{ (task.conclusion || '').indexOf('超差') >= 0 ? '检验章' : '合格' }}</div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { qcApi } from './api'
import { frozen, judgeClass, stClass } from './format'
import { sendToPrinter } from './printSheet'
import { toast } from '../../shell/ui/notice'
import { identity } from '../../shell/identity'
import { setTabTitle } from '../../shell/workspace'

const route = useRoute()
const router = useRouter()
const task = ref(null)
const items = ref([])
const form = reactive({
  equipment: '',
  temperature: '',
  humidity: '',
  inspector: '',
  inspectDate: '',
  note: ''
})
const ro = computed(() => frozen(task.value?.status) || task.value?.status === '待审核')

watch(() => route.params.id, load, { immediate: true })

function apply(row) {
  task.value = row
  if (!row) return
  setTabTitle('qc-fill', row.taskNo)
  items.value = (row.items || []).map((it) => ({ ...it }))
  form.equipment = row.equipment || ''
  form.temperature = row.temperature || ''
  form.humidity = row.humidity || ''
  form.inspector = row.inspector || ''
  form.inspectDate = row.inspectDate || ''
  form.note = row.note || ''
}

async function load() {
  const id = route.params.id
  if (!id) return
  try {
    apply(await qcApi.one(id))
  } catch (e) {
    toast(e.message || '检验单不存在', 'warn')
  }
}

function payload() {
  return {
    ...form,
    items: items.value.map((it) => ({
      id: it.id,
      v1: it.v1,
      v2: it.v2,
      v3: it.v3,
      lock1: it.lock1,
      lock2: it.lock2,
      lock3: it.lock3
    }))
  }
}

async function save() {
  apply(await qcApi.save(task.value.id, payload()))
  toast('草稿已保存')
}

async function gen(scope, col, itemId) {
  if (ro.value) return
  await qcApi.save(task.value.id, payload())
  apply(await qcApi.generate(task.value.id, { scope, col, itemId }))
  toast(scope === 'all' ? '已按区间生成实测值' : '已重算')
}

async function submit() {
  apply(await qcApi.save(task.value.id, payload()))
  const row = await qcApi.submit(task.value.id)
  apply(row)
  if (row.status !== '待审核') toast('请先生成全部实测值再提交', 'warn')
  else toast('已提交审核')
}

async function approve() {
  apply(await qcApi.approve(task.value.id))
  toast(identity.name + '已审核，检验单生效')
}

async function reject() {
  apply(await qcApi.reject(task.value.id))
  toast('已退回质检员填报', 'warn')
}

async function voidTask() {
  apply(await qcApi.voidTask(task.value.id))
  toast('检验单已作废', 'warn')
}

function print() {
  sendToPrinter({ ...task.value, items: items.value })
}
</script>
