<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <span class="brand-dot"></span>
        WebPan
      </div>
      <p class="login-sub">私有 NAS 网盘</p>
      <el-input
        v-model="password"
        type="password"
        size="large"
        placeholder="请输入访问密码"
        show-password
        @keyup.enter="submit"
      />
      <el-button
        type="primary"
        size="large"
        class="login-btn"
        :loading="loading"
        @click="submit"
      >
        登 录
      </el-button>
      <p v-if="error" class="login-error">{{ error }}</p>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import api, { AUTH_FLAG_KEY } from '../api'

const route = useRoute()
const router = useRouter()
const password = ref('')
const loading = ref(false)
const error = ref('')

async function submit() {
  if (!password.value || loading.value) return
  loading.value = true
  error.value = ''
  try {
    await api.post('/auth/login', { password: password.value })
    localStorage.setItem(AUTH_FLAG_KEY, '1')
    router.replace(route.query.redirect || '/files')
  } catch (e) {
    error.value = e.response?.data?.message || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(150deg, #1f2733 0%, #2c3e50 55%, #1c3646 100%);
  padding: 16px;
}

.login-card {
  width: 340px;
  background: rgba(255, 255, 255, 0.98);
  border-radius: 16px;
  padding: 36px 32px 28px;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.35);
}

.login-brand {
  font-size: 26px;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 10px;
  color: #1f2733;
}

.brand-dot {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: #409eff;
  box-shadow: 0 0 14px rgba(64, 158, 255, 0.8);
}

.login-sub {
  color: #909399;
  margin: 6px 0 24px;
  font-size: 13px;
}

.login-btn {
  width: 100%;
  margin-top: 16px;
}

.login-error {
  color: #f56c6c;
  font-size: 13px;
  margin: 12px 0 0;
  text-align: center;
}
</style>
