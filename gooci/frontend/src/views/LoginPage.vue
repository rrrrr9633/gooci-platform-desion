<template>
  <div class="login-page">
    <SiteHeader />
    <div class="box">
      <BrandLogo />
      <h2>工作台登录</h2>
      <el-form :model="form" @submit.prevent="submit">
        <el-form-item>
          <el-input v-model.trim="form.loginName" placeholder="账号" autocomplete="username" size="large" />
        </el-form-item>
        <el-form-item>
          <el-input v-model="form.loginPassword" type="password" show-password placeholder="密码" autocomplete="current-password" size="large" />
        </el-form-item>
        <el-button type="primary" native-type="submit" size="large" :loading="loading"
          :disabled="!form.loginName || !form.loginPassword" style="width: 100%">登录</el-button>
      </el-form>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import BrandLogo from '../components/BrandLogo.vue'
import SiteHeader from '../components/SiteHeader.vue'
import { useSessionStore } from '../stores/session'

const session = useSessionStore()
const router = useRouter()
const route = useRoute()
const loading = ref(false)
const form = reactive({ loginName: '', loginPassword: '' })

onMounted(async () => {
  try {
    await session.loadSite()
  } catch {
    // Site metadata is optional; keep the login form available.
  }
})

async function submit() {
  if (loading.value || !form.loginName || !form.loginPassword) return
  loading.value = true
  try {
    await session.login(form.loginName, form.loginPassword)
    await router.push(route.query.redirect || '/workbench/home')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page { min-height: 100%; background: linear-gradient(180deg, #d7f0f8, #fff); }
.box {
  box-sizing: border-box;
  width: min(400px, calc(100% - 32px));
  margin: 10vh auto 0;
  padding: 36px;
  background: #fff;
  border-radius: 12px;
  box-shadow: 0 10px 36px rgb(25 85 114 / 10%);
}
h2 { margin: 16px 0 24px; font-size: 20px; }
</style>
