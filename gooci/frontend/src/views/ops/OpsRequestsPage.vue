<template>
  <div class="ops-page">
    <header class="pagehead">
      <div>
        <h2>定制需求池</h2>
        <p class="sub">租户提的定制需求都到这里。同一件事被几家租户提过，在这里能看见——不做成通用能力，就是每家各改一遍。</p>
      </div>
      <div class="right">
        <span class="note">平台不能代提</span>
      </div>
    </header>
    <div class="kpis">
      <div class="kpi">
        <div class="l">收到需求</div>
        <div class="v">{{ board.receivedCount ?? 0 }}<small>条</small></div>
      </div>
      <div class="kpi hl">
        <div class="l">待评估</div>
        <div class="v">{{ board.waitCount ?? 0 }}<small>条</small></div>
      </div>
      <div class="kpi">
        <div class="l">已转回流申请</div>
        <div class="v">{{ board.backflowCount ?? 0 }}<small>条</small></div>
      </div>
      <div class="kpi">
        <div class="l">多家提过</div>
        <div class="v">{{ board.multiCount ?? 0 }}<small>条</small></div>
      </div>
    </div>
    <div class="card">
      <div class="ch">
        <h3>需求清单</h3>
        <span class="note">需求数 = 提过同一件事的租户家数，不是提了几次</span>
      </div>
      <div class="cb">
        <table>
          <thead>
            <tr>
              <th style="width:120px">需求号</th>
              <th style="width:110px">提出租户</th>
              <th>需求内容</th>
              <th style="width:96px">提出时间</th>
              <th style="width:70px">需求数</th>
              <th style="width:110px">状态</th>
              <th style="width:110px"></th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!rows.length">
              <td colspan="7" class="empty">暂无需求。只有租户在工作台提过的会出现在这里。</td>
            </tr>
            <tr v-for="row in rows" :key="row.reqNo">
              <td class="note">{{ row.reqNo }}</td>
              <td>{{ row.enterName || '—' }}</td>
              <td><b>{{ row.content }}</b></td>
              <td class="note">{{ row.askedDate || '—' }}</td>
              <td class="num">{{ row.askCount ?? 0 }}</td>
              <td><span class="tag" :class="tone(row.statusFlag)">{{ row.statusText }}</span></td>
              <td>
                <button
                  v-if="row.statusFlag === 'wait'"
                  class="btn sm"
                  type="button"
                  :disabled="acting === row.reqNo"
                  @click="pick = row"
                >转回流申请</button>
                <span v-else class="note">—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p class="banner info"><b>一个限制</b>：平台不能凭空代某个租户发起回流申请——申请必须由该租户自己提的定制需求转过来，否则升级时不知道该通知谁、也不知道该给谁回滚。</p>
    <div v-if="pick" class="mask" @click.self="pick = null">
      <div class="modal" role="dialog" aria-labelledby="backflow-title">
        <div class="mh" id="backflow-title">转成回流申请 · {{ pick.reqNo }}</div>
        <div class="mb">
          <div class="note" style="line-height:1.9">
            需求：<b>{{ pick.content }}</b><br>
            提出租户：<b>{{ pick.enterName || '—' }}</b>　同类需求共 <b>{{ pick.askCount ?? 0 }}</b> 家租户提过
          </div>
          <div class="banner info" style="margin-top:10px">
            <b>平台不能凭空代某个租户发起。</b>申请必须由该租户自己提的需求转过来——否则升级时不知道该通知谁、也不知道该给谁回滚。
          </div>
        </div>
        <div class="mf">
          <button class="btn" type="button" :disabled="!!acting" @click="pick = null">取消</button>
          <button class="btn primary" type="button" :disabled="!!acting" @click="confirmBackflow">确认转</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import opsHttp from '../../api/opsHttp'

const empty = { rows: [], receivedCount: 0, waitCount: 0, backflowCount: 0, multiCount: 0 }
const board = ref({ ...empty })
const acting = ref('')
const pick = ref(null)
const rows = computed(() => board.value.rows || [])

function tone(flag) {
  if (flag === 'wait') return 'warn'
  if (flag === 'backflow') return 'info'
  if (flag === 'absorbed') return 'ok'
  return 'plain'
}

function apply(data) {
  board.value = data || empty
}

async function load() {
  try {
    apply(await opsHttp.get('/requests'))
  } catch {
    /* 拦截器已提示 */
  }
}

async function confirmBackflow() {
  const row = pick.value
  if (!row || acting.value) return
  acting.value = row.reqNo
  try {
    apply(await opsHttp.post('/requests/backflow', { reqNo: row.reqNo }))
    pick.value = null
    ElMessage.success('已转成回流申请，等产品评审')
  } catch {
    /* 拦截器已提示 */
  } finally {
    acting.value = ''
  }
}

onMounted(load)
</script>

<style scoped>
.ops-page {
  font: 13px/1.55 -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", "PingFang SC", sans-serif;
  color: #111827;
  -webkit-font-smoothing: antialiased;
}
.pagehead { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 14px; }
.ops-page .pagehead h2 { margin: 0; font-size: 16px; font-weight: 650; letter-spacing: .2px; }
.pagehead .sub { margin: 3px 0 0; font-size: 11.5px; color: #6b7280; max-width: 720px; }
.pagehead .right { margin-left: auto; display: flex; gap: 8px; flex-wrap: wrap; }
.kpis { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 12px; }
.kpi {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px 14px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06);
}
.kpi.hl { border-color: #c7d9fb; background: linear-gradient(180deg, #f7faff, #fff); }
.kpi .l { font-size: 11.5px; color: #6b7280; }
.kpi .v { font-size: 21px; font-weight: 650; margin-top: 5px; letter-spacing: .4px; }
.kpi .v small { font-size: 11.5px; font-weight: 400; color: #6b7280; margin-left: 4px; letter-spacing: 0; }
.card {
  background: #fff; border: 1px solid #e2e8f0; border-radius: 8px;
  box-shadow: 0 1px 2px rgba(16, 24, 40, .05), 0 1px 3px rgba(16, 24, 40, .06); overflow: hidden;
}
.ch {
  padding: 10px 14px; border-bottom: 1px solid #eef2f7;
  display: flex; align-items: center; gap: 8px;
}
.ch h3 { margin: 0; font-size: 12.5px; font-weight: 600; }
.ch .note { margin-left: auto; }
.cb { overflow: auto; }
table { width: 100%; border-collapse: collapse; }
th {
  text-align: left; font-size: 11px; font-weight: 600; color: #6b7280; background: #fafbfd;
  padding: 8px 12px; border-bottom: 1px solid #e2e8f0; white-space: nowrap;
}
td { padding: 9px 12px; border-bottom: 1px solid #eef2f7; font-size: 12px; color: #374151; vertical-align: middle; }
tbody tr:last-child td { border-bottom: 0; }
tbody tr:hover { background: #fbfcfe; }
td.num { text-align: right; font-variant-numeric: tabular-nums; }
td.empty { text-align: center; color: #6b7280; padding: 28px 12px; }
.note { font-size: 11.5px; color: #6b7280; }
.tag {
  display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 4px;
  font-size: 10.5px; font-weight: 600; white-space: nowrap; border: 1px solid transparent;
}
.tag.ok { color: #15803d; background: #eefaf1; border-color: #bfe6cb; }
.tag.info { color: #1d4ed8; background: #eff5ff; border-color: #c7d9fb; }
.tag.warn { color: #b45309; background: #fff7ed; border-color: #fed7aa; }
.tag.plain { color: #6b7280; background: #f6f8fb; border-color: #e2e8f0; }
.btn {
  height: 26px; padding: 0 9px; font: inherit; font-size: 11.5px; color: #111827;
  border: 1px solid #e2e8f0; border-radius: 6px; background: #fff; cursor: pointer; white-space: nowrap;
}
.btn:hover { border-color: #c7d9fb; background: #f7faff; }
.btn:disabled { opacity: .55; cursor: not-allowed; }
.btn.primary { background: #3ba8d0; border-color: #3ba8d0; color: #fff; font-weight: 600; }
.btn.primary:hover { background: #2f96bc; }
.banner {
  margin: 12px 0 0; padding: 10px 14px; border-radius: 7px; font-size: 12px; line-height: 1.6;
  border: 1px solid #c7d9fb; background: #eff5ff; color: #1e40af;
}
.mb .banner { margin: 10px 0 0; }
.mask {
  position: fixed; inset: 0; background: rgba(17, 24, 39, .32); z-index: 100;
  display: flex; align-items: center; justify-content: center;
}
.modal {
  width: 520px; max-width: calc(100vw - 32px); background: #fff; border-radius: 10px;
  box-shadow: 0 18px 50px rgba(16, 24, 40, .22);
}
.modal .mh {
  padding: 15px 18px; border-bottom: 1px solid #e2e8f0; font-size: 13.5px; font-weight: 650;
}
.modal .mb { padding: 16px 18px; font-size: 12.5px; color: #374151; line-height: 1.75; }
.modal .mf {
  padding: 12px 18px; border-top: 1px solid #e2e8f0; display: flex; justify-content: flex-end; gap: 8px;
}
@media (max-width: 1080px) { .kpis { grid-template-columns: 1fr 1fr; } }
</style>
