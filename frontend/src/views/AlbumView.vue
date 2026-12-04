<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <h2 class="page-title">相册</h2>
        <div class="page-actions">
          <span v-if="stats" style="color: #909399; font-size: 13px">
            照片 {{ stats.images }} · 视频 {{ stats.videos }}
          </span>
        </div>
      </div>

      <div class="album-toolbar">
        <el-radio-group v-model="group">
          <el-radio-button value="day">按日</el-radio-button>
          <el-radio-button value="month">按月</el-radio-button>
          <el-radio-button value="year">按年</el-radio-button>
        </el-radio-group>
        <el-radio-group v-model="kind">
          <el-radio-button value="all">全部</el-radio-button>
          <el-radio-button value="image">图片</el-radio-button>
          <el-radio-button value="video">视频</el-radio-button>
        </el-radio-group>
        <el-select
          v-model="mountFilter"
          placeholder="全部相册"
          clearable
          style="width: 150px"
        >
          <el-option
            v-for="mount in albumMounts"
            :key="mount.id"
            :value="mount.id"
            :label="mount.name"
          />
        </el-select>
        <el-date-picker
          v-model="jumpMonth"
          type="month"
          format="YYYY年M月"
          value-format="YYYY-MM"
          placeholder="跳转到月份"
          style="width: 150px"
          @change="jumpToMonth"
        />
        <div style="flex: 1"></div>
        <el-button :loading="loading" @click="refresh">
          <el-icon><Refresh /></el-icon>
          刷新
        </el-button>
      </div>

      <el-alert
        v-if="scanningMount"
        class="scan-banner"
        type="info"
        :closable="false"
        show-icon
      >
        <template #title>
          正在扫描相册：{{ scanningMount.name }}（{{ scanningMount.scan.processed }} /
          {{ scanningMount.scan.total }}），完成后会自动刷新
        </template>
      </el-alert>

      <div v-if="!loading && items.length === 0" class="album-empty">
        <el-icon :size="52"><Picture /></el-icon>
        <p>还没有照片，请先在「挂载管理」中添加目录并等待扫描完成</p>
      </div>

      <section
        v-for="section in groups"
        :key="section.key"
        :id="'album-group-' + section.key"
        class="album-group"
      >
        <h3 class="album-group-title">
          {{ section.label }}
          <span class="count">{{ section.items.length }}</span>
        </h3>
        <div class="album-grid">
          <div
            v-for="item in section.items"
            :key="item.id"
            class="album-cell"
            @click="open(item)"
          >
            <img
              v-if="!failedIds.has(item.id)"
              :src="thumbnailUrl(item.path, 400)"
              loading="lazy"
              alt=""
              @error="failedIds.add(item.id)"
            />
            <div v-if="failedIds.has(item.id)" class="cell-placeholder">
              <el-icon>
                <VideoPlay v-if="item.kind === 'video'" />
                <Picture v-else />
              </el-icon>
            </div>
            <span v-if="item.kind === 'video'" class="video-badge">
              <el-icon><VideoPlay /></el-icon>
              {{ formatDuration(item.durationMs) || '视频' }}
            </span>
          </div>
        </div>
      </section>

      <div v-if="loading" style="text-align: center; padding: 26px; color: #909399">
        加载中…
      </div>
      <div
        v-else-if="!hasMore && items.length > 0"
        style="text-align: center; padding: 26px; color: #c0c4cc; font-size: 13px"
      >
        已经到底了
      </div>
    </div>

    <MediaViewer
      :items="items"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      locate
      @close="viewerVisible = false"
      @locate="locateItem"
    />
  </AppLayout>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AppLayout from '../layout/AppLayout.vue'
import MediaViewer from '../components/MediaViewer.vue'
import api, { formatDuration, thumbnailUrl } from '../api'

const router = useRouter()
const group = ref('day')
const kind = ref('all')
const mountFilter = ref(null)
const jumpMonth = ref('')
const items = ref([])
const failedIds = reactive(new Set())
const cursor = ref(null)
const hasMore = ref(true)
const loading = ref(false)
const viewerVisible = ref(false)
const viewerIndex = ref(0)
const stats = ref(null)
const mounts = ref([])
let pollTimer = null
let wasScanning = false

const scanningMounts = computed(() =>
  mounts.value.filter(
    (mount) => mount.scan && ['starting', 'scanning'].includes(mount.scan.phase)
  )
)
const scanningMount = computed(() => scanningMounts.value[0] || null)
const albumMounts = computed(() => mounts.value.filter((mount) => mount.albumEnabled))

const groups = computed(() => {
  const result = []
  let currentKey = null
  let current = null
  for (const item of items.value) {
    const key = groupKey(item.takenAt)
    if (key !== currentKey) {
      currentKey = key
      current = { key, label: labelFor(key), items: [] }
      result.push(current)
    }
    current.items.push(item)
  }
  return result
})

function groupKey(takenAt) {
  const date = new Date(takenAt)
  const y = date.getFullYear()
  const m = String(date.getMonth() + 1).padStart(2, '0')
  const d = String(date.getDate()).padStart(2, '0')
  if (group.value === 'year') return `${y}`
  if (group.value === 'month') return `${y}-${m}`
  return `${y}-${m}-${d}`
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

function labelFor(key) {
  const [y, m, d] = key.split('-')
  if (group.value === 'year') return `${y}年`
  if (group.value === 'month') return `${y}年${Number(m)}月`
  const date = new Date(Number(y), Number(m) - 1, Number(d))
  const base = `${Number(m)}月${Number(d)}日 ${WEEKDAYS[date.getDay()]}`
  return Number(y) === new Date().getFullYear() ? base : `${y}年${base}`
}

async function loadMore() {
  if (loading.value || !hasMore.value) return
  loading.value = true
  try {
    const res = await api.get('/album/items', {
      params: {
        limit: 200,
        kind: kind.value,
        mountId: mountFilter.value || undefined,
        cursorT: cursor.value?.takenAt,
        cursorId: cursor.value?.id
      }
    })
    items.value.push(...res.data.items)
    cursor.value = res.data.nextCursor
    hasMore.value = res.data.hasMore
  } catch (e) {
    // 已提示
  } finally {
    loading.value = false
  }
}

async function loadStats() {
  try {
    const res = await api.get('/album/stats')
    stats.value = res.data
  } catch (e) {
    // 忽略
  }
}

async function loadMounts() {
  try {
    const res = await api.get('/mounts')
    mounts.value = res.data
  } catch (e) {
    // 忽略
  }
}

function refresh() {
  items.value = []
  cursor.value = null
  hasMore.value = true
  loadMore()
  loadStats()
}

watch(kind, refresh)
watch(mountFilter, refresh)

function jumpToMonth(value) {
  if (!value) return
  const target = groups.value.find((section) => {
    if (group.value === 'year') return section.key === value.slice(0, 4)
    if (group.value === 'month') return section.key === value
    return section.key.startsWith(value + '-')
  })
  if (target) {
    document
      .getElementById('album-group-' + target.key)
      ?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  } else {
    ElMessage.info('该月份还未加载，请页面向下滑动加载更多后再试')
  }
}

function locateItem(item) {
  viewerVisible.value = false
  const idx = item.path.lastIndexOf('/')
  router.push({ path: '/files', query: { path: idx <= 0 ? '/' : item.path.substring(0, idx) } })
}

watch(scanningMounts, (list) => {
  const nowScanning = list.length > 0
  if (wasScanning && !nowScanning) {
    refresh()
  }
  wasScanning = nowScanning
})

function open(item) {
  viewerIndex.value = items.value.findIndex((entry) => entry.id === item.id)
  viewerVisible.value = true
}

function onScroll() {
  const el = document.documentElement
  if (el.scrollTop + window.innerHeight >= el.scrollHeight - 800) {
    loadMore()
  }
}

onMounted(() => {
  refresh()
  loadMounts()
  pollTimer = setInterval(loadMounts, 3000)
  window.addEventListener('scroll', onScroll, { passive: true })
})

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
  window.removeEventListener('scroll', onScroll)
})
</script>
