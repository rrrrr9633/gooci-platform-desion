<template>
  <section class="ar-page">
    <div class="ar-hd">
      <h1>权限与密级</h1>
      <div class="sp">
        <button class="ar-btn" @click="restore">恢复默认</button>
        <button class="ar-btn" @click="toast('权限表导出任务已提交')">导出权限表</button>
        <button class="ar-btn primary" @click="save">保存</button>
      </div>
    </div>

    <div class="ar-grid-acl">
      <div class="ar-panel">
        <div class="ar-phd"><h3>组织与角色</h3></div>
        <div class="ar-pbd">
          <div
            v-for="role in board.roles"
            :key="role"
            class="ar-tn"
            :class="{ on: role === currentRole }"
            @click="currentRole = role"
          >{{ role }}</div>
        </div>
      </div>

      <div class="ar-panel">
        <div class="ar-phd">
          <h3>密级 × 动作</h3>
          <div class="sp muted">勾选后点保存生效</div>
        </div>
        <div class="ar-pbd">
          <table class="ar-tbl" style="border:0">
            <thead>
              <tr>
                <th>密级</th>
                <th class="center">查看</th>
                <th class="center">下载</th>
                <th class="center">打印</th>
                <th class="center">外发</th>
                <th>说明</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, i) in grid" :key="secrets[i].name">
                <td>
                  <b>{{ secrets[i].name }}</b>
                  <div class="muted">{{ secrets[i].desc }}</div>
                </td>
                <td class="center" v-for="j in 4" :key="j">
                  <input type="checkbox" :checked="!!row[j - 1]" @change="flip(i, j - 1)">
                </td>
                <td class="muted">{{ secrets[i].name === '涉密' ? '禁止下载与复制' : '按角色授权' }}</td>
              </tr>
            </tbody>
          </table>
          <div class="muted" style="margin-top:10px">当前角色：{{ currentRole }}</div>
        </div>
      </div>

      <div class="ar-panel">
        <div class="ar-phd">
          <h3>人员 / 图号专项授权</h3>
          <div class="sp"><button class="ar-btn" @click="addGrant">添加</button></div>
        </div>
        <div class="ar-pbd">
          <div v-for="g in board.grants" :key="g.id" class="grant">
            <div><b>{{ g.title }}</b></div>
            <div class="muted">用户：{{ g.userName }} · 授权：{{ g.scope }}</div>
            <span class="tag" :class="'t-' + (g.tagKind || 'gray')">{{ g.tag }}</span>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { archiveApi } from './api'
import { toast } from '../../shell/ui/notice'

const secrets = [
  { name: '公开', desc: '无保密要求' },
  { name: '内部', desc: '企业内部资料' },
  { name: '受控', desc: '客户受控图纸' },
  { name: '涉密', desc: '客户明确保密' }
]

const board = ref({ roles: [], matrix: {}, grants: [] })
const currentRole = ref('技术员')
const snapshot = ref(null)

const grid = computed(() => board.value.matrix?.[currentRole.value] || [[0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0]])

function flip(i, j) {
  const next = board.value.matrix[currentRole.value].map((row) => [...row])
  next[i][j] = next[i][j] ? 0 : 1
  board.value.matrix[currentRole.value] = next
}

function restore() {
  if (!snapshot.value) return
  board.value.matrix = JSON.parse(JSON.stringify(snapshot.value))
  toast('已恢复为上次保存的矩阵')
}

async function save() {
  const data = await archiveApi.saveAcl({
    currentRole: currentRole.value,
    matrix: board.value.matrix
  })
  board.value = data
  snapshot.value = JSON.parse(JSON.stringify(data.matrix))
  toast('权限配置已保存')
}

async function addGrant() {
  board.value = await archiveApi.addGrant()
  toast('已添加一条专项授权')
}

onMounted(async () => {
  const data = await archiveApi.acl()
  board.value = data
  snapshot.value = JSON.parse(JSON.stringify(data.matrix))
  currentRole.value = data.currentRole || '技术员'
})
</script>
