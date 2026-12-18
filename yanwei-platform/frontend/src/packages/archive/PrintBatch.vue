<template>
  <section class="ar-page">
    <div class="ar-hd">
      <h1>批量打印</h1>
      <div class="sp">
        <button class="ar-btn" @click="router.push('/archive')">返回图档库</button>
      </div>
    </div>

    <div class="ar-grid3">
      <div class="ar-panel">
        <div class="ar-phd">
          <h3>待打印清单</h3>
          <div class="sp"><span class="tag t-blue">{{ items.length }} 个图号 · {{ pages }} 页</span></div>
        </div>
        <div class="ar-pbd nopad ar-tbl">
          <table>
            <thead>
              <tr><th>图号 / 名称</th><th>版本</th><th>份数</th><th>页数</th><th></th></tr>
            </thead>
            <tbody>
              <tr
                v-for="row in items"
                :key="row.id"
                :class="{ on: current?.id === row.id }"
                @click="current = row"
              >
                <td>
                  <div class="ar-mono ar-link">{{ row.dwgNo }}</div>
                  <div class="muted">{{ row.name }}</div>
                </td>
                <td><span class="tag t-blue">{{ row.version }}</span></td>
                <td>
                  <input
                    type="number"
                    style="width:48px"
                    :value="row.copies"
                    @change="(e) => setCopies(row, e.target.value)"
                  >
                </td>
                <td>{{ row.pages }}</td>
                <td><span class="ar-link red" @click.stop="remove(row)">移除</span></td>
              </tr>
              <tr v-if="!items.length"><td colspan="5" class="empty">清单为空，从图档库勾选后加入</td></tr>
            </tbody>
          </table>
        </div>
        <div class="ar-pft">合计 {{ items.length }} 个图号 · {{ pages }} 页</div>
      </div>

      <div class="ar-panel">
        <div class="ar-phd">
          <h3>预览核对</h3>
          <div class="sp"><button class="ar-btn" @click="preview">打印预览</button></div>
        </div>
        <div class="ar-pbd paper-box" style="position:relative">
          <div class="paper">
            <div class="meta">图号：{{ current?.dwgNo || '—' }}　版本：{{ current?.version || '—' }} / 受控</div>
            <div class="ttl">{{ current?.previewTitle || current?.name || '请选择清单项' }}</div>
            <div class="meta" style="position:absolute;left:12px;bottom:12px">沈阳市延伟电力设备配件有限公司</div>
            <div class="meta" style="position:absolute;right:12px;bottom:12px">受控版本 · 仅限生产使用</div>
            <div class="stamp">受控</div>
          </div>
          <div v-if="set.watermark" class="wm">{{ set.watermarkText }}</div>
        </div>
      </div>

      <div class="ar-panel">
        <div class="ar-phd"><h3>打印设置</h3></div>
        <div class="ar-pbd">
          <div class="ar-fld">
            <label>打印机</label>
            <select disabled>
              <option>本机已安装的打印机（系统对话框里选）</option>
            </select>
            <div class="muted" style="margin-top:6px">浏览器不能直接占有打印机，开始打印后走本机系统对话框，选已安装的真实打印机即可出纸。</div>
          </div>
          <div class="ar-form">
            <div class="ar-fld"><label>纸张</label><select v-model="set.paper"><option>A3</option><option>A4</option></select></div>
            <div class="ar-fld"><label>比例</label><select v-model="set.scale"><option>100%</option><option>适合纸张</option><option>85%</option></select></div>
            <div class="ar-fld"><label>份数</label><input type="number" v-model.number="set.copies"></div>
            <div class="ar-fld"><label>单双面</label><select v-model="set.duplex"><option>单面</option><option>双面</option></select></div>
          </div>
          <label class="check"><input type="checkbox" v-model="set.watermark"> 水印（浅灰斜排）</label>
          <div class="ar-fld"><input v-model="set.watermarkText"></div>
          <label class="check"><input type="checkbox" v-model="set.merge"> 合并打印为一个 PDF 任务</label>
          <div class="muted">分册维度</div>
          <div class="chips">
            <button class="ar-btn" @click="toast('分册还没接，先按当前清单整批出纸')">按车间</button>
            <button class="ar-btn" @click="toast('分册还没接，先按当前清单整批出纸')">按客户</button>
            <button class="ar-btn" @click="toast('分册还没接，先按当前清单整批出纸')">按图号前缀</button>
          </div>
          <button class="ar-btn" style="margin-top:10px;width:100%" @click="applyAll">应用设置到全部</button>
        </div>
        <div class="ar-pft" style="display:flex;gap:8px">
          <button class="ar-btn primary" style="flex:1" @click="submit">开始打印</button>
          <button class="ar-btn" @click="router.push('/archive')">取消</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { archiveApi } from './api'
import { openPrintPreview, sendToPrinter } from './printJob'
import { toast } from '../../shell/ui/notice'

const router = useRouter()
const items = ref([])
const current = ref(null)
const set = reactive({
  paper: 'A3',
  scale: '100%',
  copies: 2,
  duplex: '单面',
  watermark: true,
  watermarkText: '延伟电力 + 车间 + 日期 + 操作人',
  merge: true
})

const pages = computed(() => items.value.reduce((sum, row) => sum + (row.pages || 0) * (row.copies || 1), 0))

async function load() {
  items.value = await archiveApi.printItems()
  current.value = items.value[0] || null
}
async function setCopies(row, value) {
  items.value = await archiveApi.printCopies(row.id, Number(value) || 1)
  current.value = items.value.find((item) => item.id === row.id) || items.value[0]
}
async function remove(row) {
  items.value = await archiveApi.printRemove(row.id)
  current.value = items.value[0] || null
  toast('已从任务中移除')
}
async function applyAll() {
  for (const row of items.value) {
    items.value = await archiveApi.printCopies(row.id, set.copies)
  }
  current.value = items.value.find((item) => item.id === current.value?.id) || items.value[0]
  toast(`份数已改为 ${set.copies}，应用到 ${items.value.length} 个图号`)
}
function preview() {
  if (!items.value.length) {
    toast('清单为空', 'warn')
    return
  }
  const n = openPrintPreview(items.value, set)
  if (!n) toast('预览窗口被拦截，请允许弹出窗口', 'warn')
}
async function submit() {
  if (!items.value.length) {
    toast('清单为空', 'warn')
    return
  }
  const n = sendToPrinter(items.value, set)
  await archiveApi.printSubmit()
  toast(`已交给本机打印：${items.value.length} 个图号 / ${n} 张受控页（图纸原件入库后才会按页数出图）`)
}

onMounted(load)
</script>
