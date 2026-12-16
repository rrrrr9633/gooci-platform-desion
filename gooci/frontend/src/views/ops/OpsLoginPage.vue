<template>
  <div class="login-page">
    <header class="ops-login-bar">
      <BrandLogo light />
      <span>厂商运营台</span>
    </header>
    <div class="box">
      <h2>运营登录</h2>
      <p class="sub">与企业工作台分开。这里配置客服电话、企业模块与申请。</p>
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
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import BrandLogo from '../../components/BrandLogo.vue'
import opsHttp from '../../api/opsHttp'

const router = useRouter()
const loading = ref(false)
const form = reactive({ loginName: '', loginPassword: '' })

async function submit() {
  if (loading.value || !form.loginName || !form.loginPassword) return
  loading.value = true
  try {
    const data = await opsHttp.post('/auth/login', form)
    localStorage.setItem('gooci-ops-token', data.token)
    await router.push('/ops/home')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page { min-height: 100%; background: linear-gradient(180deg, #d7f0f8, #fff); }
.ops-login-bar {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 16px 32px;
  background: var(--gooci-primary);
  color: #fff;
}
.box {
  box-sizing: border-box;
  width: min(400px, calc(100% - 32px));
  margin: 10vh auto 0;
  padding: 36px;
  background: #fff;
  border-radius: 12px;
  box-shadow: 0 10px 36px rgb(25 85 114 / 10%);
}
h2 { margin: 0 0 8px; font-size: 20px; }
.sub { color: #63758a; font-size: 13px; margin: 0 0 20px; line-height: 1.6; }
</style>
