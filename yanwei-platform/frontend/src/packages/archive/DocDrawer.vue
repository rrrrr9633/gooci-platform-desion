<template>
  <div class="mask" @click.self="$emit('close')">
    <aside class="drawer">
      <div class="ov-hd">
        <b>图档详情 · {{ doc.dwgNo }}</b>
        <div class="sp" style="margin-left:auto">
          <button class="ar-btn" @click="$emit('close')">关闭</button>
        </div>
      </div>
      <div class="ov-bd">
        <div class="kvbar">
          <div><label>图号</label><b class="ar-mono">{{ doc.dwgNo }}</b></div>
          <div><label>名称</label><b>{{ doc.name }}</b></div>
          <div><label>版本</label><b>{{ doc.version }}</b></div>
          <div><label>状态</label><b>{{ doc.status }}</b></div>
          <div><label>密级</label><b>{{ doc.secret }}</b></div>
          <div><label>关联产品</label><b>{{ (doc.products || []).length }} 项</b></div>
        </div>
        <div style="display:grid;grid-template-columns:1fr 1fr;gap:14px;min-height:360px">
          <div class="ar-panel">
            <div class="ar-phd">
              <h3>图纸预览</h3>
              <div class="sp">
                <button class="ar-btn" @click="toast('放大')">＋</button>
                <button class="ar-btn" @click="toast('缩小')">－</button>
                <button class="ar-btn" @click="toast('适应窗口')">适应</button>
              </div>
            </div>
            <div class="ar-pbd paper-box" style="position:relative">
              <div class="paper">
                <div class="meta">{{ doc.dwgNo }} / {{ doc.version }}</div>
                <div class="ttl">{{ doc.previewTitle || doc.name }}</div>
                <div class="meta" style="position:absolute;right:12px;bottom:12px">{{ doc.material }}</div>
                <div class="stamp">{{ doc.status }}</div>
              </div>
              <div class="wm">延伟电力 · 李技术</div>
            </div>
          </div>
          <div>
            <div class="tabs">
              <div class="tab" :class="{ on: tab === 'base' }" @click="tab = 'base'">基本信息</div>
              <div class="tab" :class="{ on: tab === 'prod' }" @click="tab = 'prod'">关联产品</div>
              <div class="tab" :class="{ on: tab === 'ver' }" @click="tab = 'ver'">版本历史</div>
              <div class="tab" :class="{ on: tab === 'log' }" @click="tab = 'log'">操作日志</div>
            </div>
            <div class="ar-panel" style="height:320px">
              <div class="ar-pbd">
                <div v-if="tab === 'base'" class="ar-form">
                  <div class="ar-fld"><label>图号</label><input :value="doc.dwgNo" readonly></div>
                  <div class="ar-fld"><label>名称</label><input :value="doc.name" readonly></div>
                  <div class="ar-fld"><label>规格</label><input :value="doc.spec" readonly></div>
                  <div class="ar-fld"><label>材质</label><input :value="doc.material" readonly></div>
                  <div class="ar-fld"><label>执行标准</label><input :value="doc.standard" readonly></div>
                  <div class="ar-fld"><label>单重</label><input :value="doc.weight" readonly></div>
                  <div class="ar-fld"><label>工艺路线</label><input :value="doc.process" readonly></div>
                  <div class="ar-fld"><label>适用客户</label><input :value="doc.customerScope" readonly></div>
                </div>
                <table v-else-if="tab === 'prod'">
                  <thead><tr><th>物料编码</th><th>规格</th><th>材质</th><th>关联订单</th></tr></thead>
                  <tbody>
                    <tr v-for="p in doc.products || []" :key="p.code">
                      <td class="ar-mono">{{ p.code }}</td>
                      <td>{{ p.spec }}</td>
                      <td>{{ p.material }}</td>
                      <td>{{ p.orders }}</td>
                    </tr>
                    <tr v-if="!(doc.products || []).length"><td colspan="4" class="empty">暂无挂接物料</td></tr>
                  </tbody>
                </table>
                <div v-else-if="tab === 'ver'" class="tl">
                  <div v-for="v in doc.versions || []" :key="v.ver" class="ti">
                    <b>{{ v.ver }} 版 · {{ v.at }}</b>
                    <p>{{ v.note }} · {{ v.state }}</p>
                  </div>
                  <button class="ar-btn" style="margin-top:8px" @click="toast('版本对比稍后接入')">版本对比</button>
                </div>
                <div v-else class="tl">
                  <div v-for="(log, i) in doc.logs || []" :key="i" class="ti">
                    <b>{{ log.title }} · {{ log.at }}</b>
                    <p>{{ log.detail }}</p>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div class="ov-ft">
        <button class="ar-btn" @click="toast('本次查看将记录日志')">预览</button>
        <button class="ar-btn" @click="$emit('fill')">填参</button>
        <button class="ar-btn primary" :disabled="doc.status !== '受控'" @click="$emit('print')">打印</button>
        <button class="ar-btn" @click="toast('下载需审批，审批通过后链接24小时有效')">下载</button>
        <button class="ar-btn" @click="$emit('upload')">上传新版本</button>
        <button class="ar-btn" @click="toast('属性变更已记录')">编辑</button>
        <button class="ar-btn" @click="toast('已发起外发申请，需技术主管审批')">外发申请</button>
        <button class="ar-btn danger" @click="$emit('voided')">作废</button>
      </div>
    </aside>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { toast } from '../../shell/ui/notice'

defineProps({ doc: { type: Object, required: true } })
defineEmits(['close', 'print', 'voided', 'upload', 'fill'])
const tab = ref('base')
</script>
