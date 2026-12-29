<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <span class="brand-mark">W</span>
        <div class="brand-text">
          <span class="brand-name">WebPan</span>
          <span class="brand-sub">私有 NAS 网盘</span>
        </div>
      </div>
      <el-input
        v-model="password"
        type="password"
        size="large"
        placeholder="请输入访问密码"
        show-password
        class="login-input"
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
    <p class="login-foot">WebPan · 个人 NAS 网盘</p>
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
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 22px;
  padding: 16px;
  background:
    radial-gradient(52% 44% at 18% 8%, rgba(37, 99, 235, 0.1) 0%, transparent 62%),
    radial-gradient(46% 40% at 88% 92%, rgba(13, 148, 136, 0.08) 0%, transparent 62%),
    linear-gradient(180deg, #f8fafc 0%, #eef3fa 100%);
}

.login-card {
  width: 100%;
  max-width: 350px;
  background: #fff;
  border: 1px solid #e4ecfc;
  border-radius: 20px;
  padding: 34px 32px 30px;
  box-shadow: 0 24px 64px rgba(15, 23, 42, 0.1), 0 2px 8px rgba(15, 23, 42, 0.04);
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 26px;
}

.brand-mark {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #3b82f6 0%, #2563eb 60%, #1d4ed8 100%);
  color: #fff;
  font-size: 19px;
  font-weight: 800;
  box-shadow: 0 6px 14px rgba(37, 99, 235, 0.3);
}

.brand-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.brand-name {
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #0f172a;
  line-height: 1.2;
}

.brand-sub {
  font-size: 12px;
  color: #94a3b8;
}

.login-input {
  width: 100%;
}

.login-input :deep(.el-input__wrapper) {
  height: 44px;
  border-radius: 10px;
}

.login-btn {
  width: 100%;
  height: 44px;
  margin-top: 14px;
  border-radius: 10px;
  font-size: 15px;
  letter-spacing: 2px;
}

.login-error {
  color: #dc2626;
  font-size: 13px;
  margin: 12px 0 0;
  text-align: center;
}

.login-foot {
  margin: 0;
  font-size: 12px;
  color: #a5b2c5;
}

@media (max-width: 420px) {
  .login-card {
    padding: 28px 22px 24px;
    border-radius: 16px;
  }
}
</style>
