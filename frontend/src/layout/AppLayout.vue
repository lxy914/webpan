<template>
  <div class="app-shell">
    <header class="app-mobile-bar">
      <button
        type="button"
        class="mobile-menu-btn"
        aria-label="打开导航菜单"
        @click="drawerOpen = true"
      >
        <el-icon :size="20"><Menu /></el-icon>
      </button>
      <div class="app-logo">
        <span class="logo-mark">W</span>
        <span>WebPan</span>
      </div>
    </header>
    <div v-if="drawerOpen" class="app-sidebar-mask" @click="drawerOpen = false"></div>
    <aside class="app-sidebar" :class="{ open: drawerOpen }">
      <div class="app-logo">
        <span class="logo-mark">W</span>
        <span>WebPan</span>
      </div>
      <el-menu class="app-menu" :default-active="activeMenu" router @select="drawerOpen = false">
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
import { computed, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import api, { AUTH_FLAG_KEY } from '../api'

const route = useRoute()
const router = useRouter()
const drawerOpen = ref(false)

const activeMenu = computed(() => {
  const path = route.path
  if (path.startsWith('/album')) return '/album'
  if (path.startsWith('/mounts')) return '/mounts'
  if (path.startsWith('/shares')) return '/shares'
  return '/files'
})

watch(
  () => route.path,
  () => {
    drawerOpen.value = false
  }
)

// 抽屉打开时锁住背景页面滚动
watch(drawerOpen, (open) => {
  document.body.style.overflow = open ? 'hidden' : ''
})

onUnmounted(() => {
  document.body.style.overflow = ''
})

async function logout() {
  drawerOpen.value = false
  try {
    await api.post('/auth/logout')
  } catch (e) {
    // 忽略登出接口异常，本地状态照常清理
  }
  localStorage.removeItem(AUTH_FLAG_KEY)
  router.replace('/login')
}
</script>
