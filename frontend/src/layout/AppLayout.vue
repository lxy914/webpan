<template>
  <div class="app-shell">
    <aside class="app-sidebar">
      <div class="app-logo">
        <span class="logo-mark">W</span>
        <span>WebPan</span>
      </div>
      <el-menu class="app-menu" :default-active="activeMenu" router>
        <el-menu-item index="/files">
          <el-icon><Folder /></el-icon>
          <span>文件</span>
        </el-menu-item>
        <el-menu-item index="/album">
          <el-icon><Picture /></el-icon>
          <span>相册</span>
        </el-menu-item>
        <el-menu-item index="/mounts">
          <el-icon><Coin /></el-icon>
          <span>挂载管理</span>
        </el-menu-item>
        <el-menu-item index="/shares">
          <el-icon><Share /></el-icon>
          <span>分享管理</span>
        </el-menu-item>
        <el-menu-item index="/recycle">
          <el-icon><Delete /></el-icon>
          <span>回收站</span>
        </el-menu-item>
      </el-menu>
      <div class="app-sidebar-footer">
        <el-button text style="width: 100%; justify-content: flex-start" @click="logout">
          <el-icon><SwitchButton /></el-icon>
          &nbsp;退出登录
        </el-button>
      </div>
    </aside>
    <main class="app-main">
      <slot />
    </main>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import api, { AUTH_FLAG_KEY } from '../api'

const route = useRoute()
const router = useRouter()

const activeMenu = computed(() => {
  const path = route.path
  if (path.startsWith('/album')) return '/album'
  if (path.startsWith('/mounts')) return '/mounts'
  if (path.startsWith('/shares')) return '/shares'
  if (path.startsWith('/recycle')) return '/recycle'
  return '/files'
})

async function logout() {
  try {
    await api.post('/auth/logout')
  } catch (e) {
    // 忽略登出接口异常，本地状态照常清理
  }
  localStorage.removeItem(AUTH_FLAG_KEY)
  router.replace('/login')
}
</script>
