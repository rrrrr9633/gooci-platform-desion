<template>
  <section class="qc-page actors-page">
    <div class="qc-hd">
      <h1>身份权限</h1>
      <span class="muted">先设置角色可用的入口，再为账号分配角色</span>
      <div class="sp">
        <button class="qc-btn primary" :disabled="!identity.admin" @click="save">保存</button>
      </div>
    </div>
    <div class="actor-panels">
      <div class="qc-box">
        <h4>角色与入口</h4>
        <div class="qc-tbl">
          <table aria-label="角色与入口">
            <thead>
              <tr>
                <th scope="col">角色</th>
                <th v-for="entry in ENTRIES" :key="entry.code" scope="col">{{ entry.name }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="role in roles" :key="role.code">
                <td>{{ role.name }}{{ role.admin ? '（全开）' : '' }}</td>
                <td v-for="entry in ENTRIES" :key="entry.code">
                  <input
                    type="checkbox"
                    :aria-label="`${role.name}：${entry.name}`"
                    :checked="role.admin || role.entries.includes(entry.code)"
                    :disabled="role.admin || !identity.admin"
                    @change="toggleEntry(role, entry.code, $event.target.checked)"
                  >
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <div class="qc-box">
        <h4>人员与角色</h4>
        <div class="qc-hint">
          这里只列出从谷器工作台进入过延伟的账号，不是工作台的实时人员名单。同名或同手机号时，请按谷器用户 ID 核对。
          首位进入者自动成为管理员，未分配角色的账号没有业务菜单。
        </div>
        <div class="qc-tbl">
          <table aria-label="人员与角色">
            <thead>
              <tr>
                <th scope="col">姓名</th>
                <th scope="col">谷器用户 ID</th>
                <th scope="col">手机</th>
                <th scope="col">职务</th>
                <th scope="col">延伟角色</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in people" :key="row.id">
                <td>
                  {{ row.name }}
                  <strong v-if="isCurrent(row.goociUid)" class="current-account">当前账号</strong>
                </td>
                <td class="actor-uid">{{ row.goociUid || '—' }}</td>
                <td>{{ row.mobile || '—' }}</td>
                <td>{{ row.title || '—' }}</td>
                <td>
                  <div class="actor-roles">
                    <label v-for="role in roles" :key="role.code">
                      <input
                        type="checkbox"
                        :checked="row.roles.includes(role.code)"
                        :disabled="!identity.admin"
                        @change="toggleRole(row, role.code, $event.target.checked)"
                      >
                      {{ role.name }}
                    </label>
                  </div>
                </td>
              </tr>
              <tr v-if="!people.length">
                <td colspan="5" class="empty">还没有人从谷器工作台进入延伟</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.actors-page, .actors-page .qc-hd { min-width: 0; }
.actors-page .qc-hd { flex-wrap: wrap; }
.actor-panels {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  gap: 12px;
  overflow: auto;
}
.actor-panels .qc-tbl { flex: none; border: none; border-radius: 0; }
.actor-panels input[type="checkbox"] { width: 16px; height: 16px; margin: 0; vertical-align: middle; }
.actor-panels .actor-uid {
  width: 21ch;
  min-width: 12ch;
  white-space: normal;
  overflow-wrap: anywhere;
  font-family: ui-monospace, monospace;
}
.current-account { margin-left: 6px; font-size: 12px; }
.actor-roles { display: flex; flex-wrap: wrap; gap: 8px 16px; min-width: 10em; }
.actor-roles label { display: inline-flex; align-items: center; gap: 6px; }
</style>

<script setup>
import { onMounted, ref } from 'vue'
import http from '../api/http'
import { identity } from './identity'
import '../packages/qc/qc.css'

function isCurrent(uid) {
  return !!String(uid ?? '').trim() && String(uid) === String(identity.id ?? '')
}

const ENTRIES = [
  { code: 'draw', name: '图文档' },
  { code: 'order', name: '订单' },
  { code: 'qc', name: '质检' },
  { code: 'report', name: '报告' },
  { code: 'delivery', name: '发货' }
]

const roles = ref([])
const people = ref([])

function toggleEntry(role, code, on) {
  const set = new Set(role.entries)
  if (on) set.add(code)
  else set.delete(code)
  role.entries = [...set]
}

function toggleRole(row, code, on) {
  const set = new Set(row.roles)
  if (on) set.add(code)
  else set.delete(code)
  row.roles = [...set]
}

async function load() {
  if (!identity.admin) return
  try {
    roles.value = await http.get('/roles')
    people.value = await http.get('/actors')
  } catch {
    roles.value = []
    people.value = []
  }
}

async function save() {
  for (const role of roles.value) {
    await http.put(`/roles/${role.id}`, { name: role.name, entries: role.entries })
  }
  for (const row of people.value) {
    await http.put(`/actors/${row.id}/roles`, { roleCodes: row.roles })
  }
  await load()
}

onMounted(load)
</script>
