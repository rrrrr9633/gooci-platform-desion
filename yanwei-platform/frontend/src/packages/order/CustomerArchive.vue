<template>
  <section class="od-page">
    <div class="od-hd">
      <h1>客户归档</h1>
      <div class="sp">
        <button class="od-btn primary" @click="formOn = true">为该客户建单</button>
      </div>
    </div>
    <div class="od-hint">按客户名称模糊检索即可看到全部历史订单。散户逻辑与普通客户一致，归档节点挂在「散户」下，表格内仍标注真实客户名。</div>
    <div class="od-body">
      <div class="od-card od-tree">
        <div class="cap">客户树</div>
        <label class="od-search">
          <svg viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="7" cy="7" r="4.2" fill="none" stroke="currentColor" stroke-width="1.4"/>
            <path d="M10.2 10.2L13.5 13.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/>
          </svg>
          <input v-model="kw" placeholder="客户名称模糊检索">
        </label>
        <div v-for="node in shown" :key="node.code">
          <div class="od-tn" :class="{ on: on === node.code }" @click="pick(node)">
            {{ node.name }} <span class="c">{{ node.qty }}</span>
          </div>
          <div v-if="node.children?.length" class="od-lv2">
            <div
              v-for="ch in node.children.filter((c) => !kw || c.name.includes(kw))"
              :key="ch.code"
              class="od-tn"
              :class="{ on: on === ch.code }"
              @click="pick(ch)"
            >
              {{ ch.name }} <span class="c">{{ ch.qty }}</span>
            </div>
          </div>
        </div>
        <div v-if="!shown.length" class="muted">无匹配客户</div>
      </div>
      <div class="od-card od-main">
        <div class="od-phd">
          <h3>{{ current?.name || '' }} · 历史订单</h3>
          <div class="sp"><span class="muted">{{ current?.meta }}</span></div>
        </div>
        <div class="od-tbl" style="border:none;flex:1">
          <table>
            <thead>
              <tr>
                <th>订单号</th><th>真实客户名</th><th>下单日期</th><th>交期</th><th>金额</th><th>回款</th><th>状态</th><th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.id">
                <td class="od-mono od-link" @click="open(row)">{{ row.orderNo }}</td>
                <td>{{ row.realCust }}</td>
                <td>{{ row.orderDate }}</td>
                <td>{{ row.dueDate }}</td>
                <td class="od-right">{{ money(row.amount) }}</td>
                <td><span class="tag" :class="payClass(row.payStatus)">{{ row.payStatus }}</span></td>
                <td><span class="tag" :class="stClass(row.status)">{{ row.status }}</span></td>
                <td><span class="od-link" @click="open(row)">详情</span></td>
              </tr>
              <tr v-if="!rows.length"><td colspan="8" class="empty">该客户暂无订单</td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
    <OrderFormModal v-if="formOn" :cust-code="on" @close="formOn = false" @ok="onSaved" />
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { orderApi } from './api'
import { money, payClass, stClass } from './format'
import { toast } from '../../shell/ui/notice'
import OrderFormModal from './OrderFormModal.vue'

const router = useRouter()
const tree = ref([])
const rows = ref([])
const on = ref('')
const current = ref(null)
const kw = ref('')
const formOn = ref(false)

const shown = computed(() => tree.value.filter((n) => {
  if (!kw.value) return true
  if (n.name.includes(kw.value)) return true
  return (n.children || []).some((c) => c.name.includes(kw.value))
}))

function findNode(code, nodes = tree.value) {
  for (const n of nodes) {
    if (n.code === code) return n
    const hit = findNode(code, n.children || [])
    if (hit) return hit
  }
  return null
}

async function pick(node) {
  on.value = node.code
  current.value = node
  try {
    rows.value = await orderApi.byCustomer(node.code)
  } catch (e) {
    toast(e.message || '客户订单不可用', 'warn')
  }
}

function open(row) {
  router.push('/orders/' + row.id)
}

async function onSaved(row) {
  formOn.value = false
  tree.value = await orderApi.tree()
  const node = findNode(on.value) || tree.value[0]
  if (node) await pick(node)
  if (row?.id) router.push('/orders/' + row.id)
}

onMounted(async () => {
  try {
    tree.value = await orderApi.tree()
    if (tree.value[0]) await pick(tree.value[0])
  } catch (e) {
    toast(e.message || '客户树不可用', 'warn')
  }
})
</script>
