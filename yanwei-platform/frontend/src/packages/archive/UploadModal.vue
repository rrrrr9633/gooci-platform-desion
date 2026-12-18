<template>
  <div class="mask" @click.self="$emit('close')">
    <div class="modal">
      <div class="ov-hd"><b>新增图档</b></div>
      <div class="ov-bd">
        <div class="drop" @click="fileEl.click()">
          {{ file ? file.name : '点击选择文件' }}
          <br><span class="muted">DOC / DOCX / PDF / WMF / JPG，能出页的会同时抽出填参首版</span>
        </div>
        <input ref="fileEl" type="file" accept=".doc,.docx,.pdf,.rtf,.wmf,.png,.jpg,.jpeg,.webp" hidden @change="onFile">
        <div class="ar-form" style="margin-top:14px">
          <div class="ar-fld"><label>图号</label><input v-model="form.dwgNo" placeholder="如 HC-5-1234-01"></div>
          <div class="ar-fld"><label>名称</label><input v-model="form.name"></div>
          <div class="ar-fld"><label>版本号</label><input v-model="form.version" placeholder="如 B"></div>
          <div class="ar-fld">
            <label>密级</label>
            <select v-model="form.secret">
              <option>内部</option>
              <option>受控</option>
              <option>涉密</option>
            </select>
          </div>
          <div class="ar-fld">
            <label>图纸类别</label>
            <select v-model="form.category">
              <option>产品图纸</option>
              <option>图纸附表</option>
              <option>工艺文件</option>
            </select>
          </div>
          <label class="check"><input type="checkbox" v-model="tryFill"> 能出页则生成填参首版</label>
        </div>
      </div>
      <div class="ov-ft">
        <button class="ar-btn" @click="$emit('close')">取消</button>
        <button class="ar-btn primary" @click="ok">确认挂接</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { archiveApi } from './api'
import { toast } from '../../shell/ui/notice'

const emit = defineEmits(['close', 'ok'])
const form = reactive({ dwgNo: '', name: '', version: 'A', secret: '内部', category: '产品图纸' })
const fileEl = ref(null)
const file = ref(null)
const tryFill = ref(true)

function onFile(ev) {
  file.value = ev.target.files?.[0] || null
}

async function ok() {
  if (!form.dwgNo) {
    toast('请填写图号', 'warn')
    return
  }
  const doc = await archiveApi.createDoc({ ...form })
  if (tryFill.value && file.value) {
    try {
      await archiveApi.fillIngest(file.value, doc.id)
      toast('图档已入库，填参首版已抽出')
    } catch (e) {
      toast(e.message || '图档已入库，这张图没抽出填参，可到填参页补传', 'warn')
    }
  }
  emit('ok')
}
</script>
