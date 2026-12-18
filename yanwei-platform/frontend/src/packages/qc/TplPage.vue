<template>
  <section class="qc-page">
    <div class="qc-hd">
      <h1>报告模板设计器</h1>
      <span class="muted">随货纸面版式 · 不是图纸填参模板</span>
      <div class="sp">
        <button class="qc-btn" @click="copy">复制模板</button>
        <button class="qc-btn" @click="save">保存</button>
        <button class="qc-btn" @click="setDefault">设默认</button>
        <button class="qc-btn primary" @click="publish">发布</button>
      </div>
    </div>

    <div class="qc-hint">草稿没人用。起名并发布后，发货管理勾选「合格证 / 质量检验报告 / 材质单」时按种类套版式；同一类点「设默认」才换绑。上汽合格证优先用名字带「上汽」的。</div>

    <div class="qc-toolbar">
      <button class="qc-btn" @click="openCreate">＋ 新建模板</button>
      <button class="qc-btn" @click="openSaveAs">另存为</button>
      <button class="qc-btn" @click="toast('画布即预览')">预览</button>
      <button class="qc-btn" @click="remove">删除</button>
      <select v-model.number="tplId" @change="loadOne" style="margin-left:8px">
        <option v-for="t in list" :key="t.id" :value="t.id">{{ optLabel(t) }}</option>
      </select>
      <label class="qc-name">
        名称
        <input v-if="cur" v-model="cur.tplName" placeholder="如 力学性能（拉伸）">
      </label>
      <label class="qc-name">
        种类
        <select v-if="cur" v-model="cur.rptType">
          <option>质量检验报告</option>
          <option>合格证</option>
          <option>材质单</option>
        </select>
      </label>
      <span class="tag t-blue">{{ cur?.ver || '' }}{{ cur?.isDef ? ' · 默认' : '' }}</span>
      <span class="tag" :class="cur?.status === '已发布' ? 't-green' : 't-orange'">{{ cur?.status }}</span>
    </div>

    <div class="qc-split tpl">
      <div class="qc-box">
        <h4>字段库</h4>
        <div class="qc-scroll" style="padding:10px">
          <input v-model="kw" placeholder="搜索字段" style="width:100%;margin-bottom:10px;border:1px solid #d8d4c8;padding:6px">
          <template v-for="group in groups" :key="group.name">
            <div class="mini muted" style="margin:10px 0 6px">{{ group.name }}</div>
            <button
              v-for="f in group.items.filter((x) => !kw || x.label.includes(kw))"
              :key="f.id"
              class="qc-pill"
              :class="{ on: blk(f.id)?.on }"
              @click="toggle(f.id)"
            >{{ f.label }}</button>
          </template>
        </div>
      </div>

      <div class="qc-box">
        <h4>
          A4 画布
          <span class="ar">
            <button class="qc-btn" :class="{ primary: gridOn }" @click="gridOn = !gridOn">网格</button>
            <button class="qc-btn" @click="toast('已按左对齐')">对齐</button>
            <button class="qc-btn">100%</button>
          </span>
        </h4>
        <div class="qc-a4-wrap" :class="{ grid: gridOn }">
          <div class="qc-a4" @click.self="sel = ''">
            <div v-if="on('company')" class="qc-blk" :class="{ on: sel === 'company' }" @click.stop="sel = 'company'" style="text-align:center;font-weight:700;font-size:16px">
              {{ cur?.company || '沈阳市延伟电力设备配件有限公司' }}
            </div>
            <div v-if="on('title')" class="qc-blk" :class="{ on: sel === 'title' }" @click.stop="sel = 'title'" style="text-align:center;font-size:13px;margin:4px 0 14px">
              {{ spaced(cur?.title || '质量检验报告') }}
            </div>
            <div v-if="on('logo')" class="qc-logo">LOGO</div>
            <div v-if="on('meta')" class="qc-blk qc-a4-meta" :class="{ on: sel === 'meta' }" @click.stop="sel = 'meta'">
              <span>报告编号：YW-261124-03</span>
              <span>图号：SQ-2-3456-07</span>
              <span>材质：35CrMoA</span>
            </div>
            <div v-if="on('items')" class="qc-blk qc-a4-tbl" :class="{ on: sel === 'items' }" @click.stop="sel = 'items'">
              <div class="hd"><span>检验项目</span><span>标准区间</span><span>实测值</span><span>判定</span></div>
              <div><span>抗拉强度Rm</span><span>930~1080</span><span>1002</span><span>合格</span></div>
              <div><span>屈服强度ReL</span><span>≥785</span><span>856</span><span>合格</span></div>
            </div>
            <div v-if="on('conclusion')" class="qc-blk" :class="{ on: sel === 'conclusion' }" @click.stop="sel = 'conclusion'" style="margin-top:20px;font-size:11px">
              结论：<b style="color:#2f6b45">合格</b>
            </div>
            <div v-if="on('sign')" class="qc-blk qc-a4-sign" :class="{ on: sel === 'sign' }" @click.stop="sel = 'sign'">
              <span>检验员：陈质检</span>
              <span>审核人：________</span>
              <span>批准人：________</span>
            </div>
            <div v-if="on('qr')" class="qc-blk qc-a4-qr" :class="{ on: sel === 'qr' }" @click.stop="sel = 'qr'">
              <div class="box">二维码</div>
              <span>扫码核验本报告</span>
            </div>
            <div v-if="on('stamp')" class="qc-a4-stamp" :class="{ on: sel === 'stamp' }" @click.stop="sel = 'stamp'">检验专用章</div>
          </div>
        </div>
      </div>

      <div class="qc-box">
        <h4>属性面板</h4>
        <div class="qc-scroll" style="padding:12px">
          <div class="qc-bind">{{ cur?.bindHint || '选一份模板后看绑定说明。' }}</div>
          <div v-if="!picked" class="muted">点选字段库或画布块后编辑属性。不支持自由拖拽排版。</div>
          <div v-else class="qc-form" style="grid-template-columns:1fr;padding:0;gap:10px">
            <div class="qc-fld"><label>字段名称</label><input v-model="picked.label"></div>
            <div class="qc-fld">
              <label>数据来源</label>
              <select v-model="picked.src">
                <option>绑定数据集（检验项目）</option>
                <option>固定文本</option>
                <option>系统变量</option>
              </select>
            </div>
            <template v-if="picked.id === 'items'">
              <div class="qc-fld"><label>单位</label><input v-model="picked.unit"></div>
              <div class="qc-fld">
                <label>小数位</label>
                <select v-model.number="picked.dec">
                  <option :value="0">0</option>
                  <option :value="1">1</option>
                  <option :value="2">2</option>
                </select>
              </div>
              <div class="qc-fld">
                <label>是否自动生成</label>
                <select v-model="picked.autoGen">
                  <option :value="true">是</option>
                  <option :value="false">否</option>
                </select>
              </div>
            </template>
            <div v-if="picked.id === 'company'" class="qc-fld"><label>企业名称</label><input v-model="cur.company"></div>
            <div v-if="picked.id === 'title'" class="qc-fld"><label>报告标题</label><input v-model="cur.title"></div>
            <div class="qc-fld"><label>宽度</label><input v-model="picked.width"></div>
            <div class="qc-fld">
              <label>对齐</label>
              <select v-model="picked.align">
                <option value="left">左对齐</option>
                <option value="center">居中</option>
                <option value="right">右对齐</option>
              </select>
            </div>
          </div>
          <div class="muted" style="margin-top:14px">画布按开关显示块。已生成的发货报告继续用当时写入的模板名。</div>
        </div>
      </div>
    </div>

    <div v-if="dlg.on" class="qc-mask" @click.self="dlg.on = false">
      <div class="qc-modal" style="width:min(420px,94vw)">
        <div class="ov-hd"><b>{{ dlg.mode === 'create' ? '新建报告模板' : '另存为新模板' }}</b></div>
        <div class="ov-bd">
          <div class="qc-hint" style="margin-bottom:12px">先起名。草稿只在本页改；发布后才给发货用。</div>
          <div class="qc-form" style="grid-template-columns:1fr;padding:0">
            <div class="qc-fld">
              <label>模板名称</label>
              <input v-model="dlg.tplName" placeholder="如 力学性能（拉伸）">
            </div>
            <div class="qc-fld">
              <label>报告种类</label>
              <select v-model="dlg.rptType">
                <option>质量检验报告</option>
                <option>合格证</option>
                <option>材质单</option>
              </select>
            </div>
          </div>
        </div>
        <div class="ov-ft">
          <button class="qc-btn" @click="dlg.on = false">取消</button>
          <button class="qc-btn primary" @click="confirmDlg">确定</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { qcApi } from './api'
import { toast } from '../../shell/ui/notice'

const GROUPS = [
  { name: '表头字段', items: [
    { id: 'company', label: '企业名称' },
    { id: 'title', label: '报告标题' },
    { id: 'meta', label: '图号 / 规格 / 材质' }
  ]},
  { name: '检验项目（绑定数据集）', items: [
    { id: 'items', label: '检验项目表格' }
  ]},
  { name: '结论 / 签字 / 其他', items: [
    { id: 'conclusion', label: '检验结论' },
    { id: 'sign', label: '签字区' },
    { id: 'qr', label: '二维码' },
    { id: 'logo', label: '企业LOGO' },
    { id: 'stamp', label: '检验专用章' }
  ]}
]

const groups = GROUPS
const list = ref([])
const tplId = ref(null)
const cur = ref(null)
const layout = ref([])
const sel = ref('items')
const kw = ref('')
const gridOn = ref(false)
const dlg = reactive({ on: false, mode: 'create', tplName: '', rptType: '质量检验报告' })

const picked = computed(() => layout.value.find((b) => b.id === sel.value) || null)

function blk(id) {
  return layout.value.find((b) => b.id === id)
}

function on(id) {
  return !!blk(id)?.on
}

function parseLayout(json) {
  try {
    const arr = JSON.parse(json || '[]')
    return Array.isArray(arr) ? arr : []
  } catch {
    return []
  }
}

function apply(t) {
  cur.value = t
  tplId.value = t.id
  layout.value = parseLayout(t.layoutJson)
  if (!layout.value.find((b) => b.id === sel.value)) sel.value = layout.value[0]?.id || ''
}

function toggle(id) {
  const b = blk(id)
  if (!b) return
  b.on = !b.on
  sel.value = id
}

function body() {
  return {
    tplName: cur.value.tplName,
    rptType: cur.value.rptType,
    company: cur.value.company,
    title: cur.value.title,
    layoutJson: JSON.stringify(layout.value)
  }
}

async function reloadList(keepId) {
  list.value = await qcApi.tpls()
  const id = keepId || tplId.value || list.value[0]?.id
  if (!id) {
    cur.value = null
    layout.value = []
    return
  }
  const hit = list.value.find((t) => t.id === id) || list.value[0]
  apply(hit)
}

async function loadOne() {
  if (!tplId.value) return
  try {
    apply(await qcApi.tpl(tplId.value))
  } catch (e) {
    toast(e.message || '模板加载失败', 'warn')
  }
}

async function save() {
  if (!cur.value) return
  try {
    apply(await qcApi.saveTpl(cur.value.id, body()))
    list.value = await qcApi.tpls()
    toast('模板已保存')
  } catch (e) {
    toast(e.message || '保存失败', 'warn')
  }
}

async function publish() {
  if (!cur.value) return
  if (unnamed(cur.value.tplName)) {
    toast('先给模板起名再发布，发货才能认', 'warn')
    return
  }
  try {
    await qcApi.saveTpl(cur.value.id, body())
    apply(await qcApi.publishTpl(cur.value.id))
    list.value = await qcApi.tpls()
    toast('模板已发布 ' + cur.value.ver)
  } catch (e) {
    toast(e.message || '发布失败', 'warn')
  }
}

async function setDefault() {
  if (!cur.value) return
  if (unnamed(cur.value.tplName) || cur.value.status !== '已发布') {
    toast('先起名并发布，再设为发货默认', 'warn')
    return
  }
  try {
    apply(await qcApi.defaultTpl(cur.value.id))
    list.value = await qcApi.tpls()
    toast('已设为默认模板')
  } catch (e) {
    toast(e.message || '设置失败', 'warn')
  }
}

async function copy() {
  if (!cur.value) return
  try {
    await qcApi.saveTpl(cur.value.id, body())
    const t = await qcApi.copyTpl(cur.value.id)
    await reloadList(t.id)
    toast('已复制为新模板')
  } catch (e) {
    toast(e.message || '复制失败', 'warn')
  }
}

function unnamed(name) {
  return !String(name || '').trim() || String(name).trim() === '未命名模板'
}

function optLabel(t) {
  const draft = t.status === '草稿' ? '（草稿）' : ''
  const def = t.isDef ? ' · 默认' : ''
  return `${t.rptType} · ${t.tplName}${draft}${def}`
}

function openCreate() {
  dlg.on = true
  dlg.mode = 'create'
  dlg.tplName = ''
  dlg.rptType = '质量检验报告'
}

function openSaveAs() {
  if (!cur.value) return
  dlg.on = true
  dlg.mode = 'saveAs'
  dlg.tplName = (cur.value.tplName || '模板') + ' 副本'
  dlg.rptType = cur.value.rptType || '质量检验报告'
}

async function confirmDlg() {
  const name = dlg.tplName.trim()
  if (unnamed(name)) {
    toast('先起名，不要用未命名', 'warn')
    return
  }
  try {
    if (dlg.mode === 'create') {
      const t = await qcApi.createTpl({ tplName: name, rptType: dlg.rptType })
      dlg.on = false
      await reloadList(t.id)
      toast('已新建草稿，发布后发货才用')
      return
    }
    await qcApi.saveTpl(cur.value.id, body())
    const t = await qcApi.createTpl({
      tplName: name,
      rptType: dlg.rptType,
      company: cur.value.company,
      title: cur.value.title,
      layoutJson: JSON.stringify(layout.value)
    })
    dlg.on = false
    await reloadList(t.id)
    toast('已另存为新草稿')
  } catch (e) {
    toast(e.message || '保存失败', 'warn')
  }
}

async function remove() {
  if (!cur.value) return
  if (cur.value.isDef) {
    toast('默认模板不能删', 'warn')
    return
  }
  try {
    const ok = await qcApi.removeTpl(cur.value.id)
    if (!ok) {
      toast('默认模板不能删', 'warn')
      return
    }
    tplId.value = null
    await reloadList()
    toast('模板已删除')
  } catch (e) {
    toast(e.message || '删除失败', 'warn')
  }
}

function spaced(s) {
  const t = String(s || '')
  if (t.length <= 8) return t.split('').join(' ')
  return t
}

onMounted(async () => {
  try {
    await reloadList()
  } catch (e) {
    toast(e.message || '模板加载失败', 'warn')
  }
})
</script>
