<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <h2 class="page-title">相册</h2>
        <div class="page-actions">
          <span v-if="stats" style="color: #94a3b8; font-size: 13px">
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
        <el-radio-group v-model="cellSize" size="small" @change="onCellSizeChange">
          <el-radio-button value="220">大</el-radio-button>
          <el-radio-button value="148">中</el-radio-button>
          <el-radio-button value="100">小</el-radio-button>
        </el-radio-group>
        <el-tag
          v-if="startFrom"
          size="small"
          closable
          title="关闭并回到最新"
          @close="backToLatest"
        >
          {{ startFrom.label }}
        </el-tag>
        <div style="flex: 1"></div>
        <template v-if="selectMode">
          <span class="selection-hint">已选 {{ selectedIds.size }} 项</span>
          <el-button :disabled="items.length === 0" @click="selectAllLoaded">全选已加载</el-button>
          <el-button
            type="danger"
            plain
            :disabled="selectedIds.size === 0"
            :loading="deleting"
            @click="deleteSelected"
          >
            <el-icon><Delete /></el-icon>
            删除
          </el-button>
          <el-button @click="exitSelectMode">退出选择</el-button>
        </template>
        <el-button v-else @click="enterSelectMode">
          <el-icon><Select /></el-icon>
          选择
        </el-button>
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
          正在扫描相册：{{ scanningMount.name }}（已处理 {{ scanningMount.scan.processed }} / 已发现
          {{ scanningMount.scan.total }} 个文件，跳过 {{ scanningMount.scan.dirsSkipped }} 个未变更目录），
          完成后会自动刷新
        </template>
        <el-progress
          v-if="scanningMount.scan.phase === 'scanning' && scanningMount.scan.total > 0"
          class="scan-progress"
          :percentage="scanPercent"
          :stroke-width="5"
          :show-text="false"
          striped
          striped-flow
        />
      </el-alert>

      <div v-if="!loading && items.length === 0" class="album-empty">
        <el-icon :size="52"><Picture /></el-icon>
        <p>还没有照片，请先在「挂载管理」中添加目录并等待扫描完成</p>
      </div>

      <div v-if="loadingNewer" style="text-align: center; padding: 10px; color: #94a3b8">
        加载更新的照片…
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
        <div class="album-grid" :style="{ '--album-cell-size': cellSize + 'px' }">
          <div
            v-for="item in section.items"
            :key="item.id"
            class="album-cell"
            :class="{ selected: selectedIds.has(item.id) }"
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
            <span
              v-if="selectMode"
              class="select-check"
              :class="{ checked: selectedIds.has(item.id) }"
            >
              <el-icon v-if="selectedIds.has(item.id)"><Check /></el-icon>
            </span>
            <span v-if="item.kind === 'video'" class="video-badge">
              <el-icon><VideoPlay /></el-icon>
              {{ formatDuration(item.durationMs) || '视频' }}
            </span>
          </div>
        </div>
      </section>

      <div v-if="loading" style="text-align: center; padding: 26px; color: #94a3b8">
        加载中…
      </div>
      <div
        v-else-if="!hasMore && items.length > 0"
        style="text-align: center; padding: 26px; color: #b6c2d4; font-size: 13px"
      >
        已经到底了
      </div>

      <!-- 可拖动时间轴：按住上下拖动快速定位到某个月 -->
      <div
        v-if="timeline.length > 1"
        class="album-rail"
        :class="{ dragging: railDragging }"
        @pointerdown="startRailDrag"
      >
        <div class="album-rail-line"></div>
        <span
          v-for="tick in railTicks"
          :key="tick.key"
          class="album-rail-tick"
          :class="{ year: tick.yearStart }"
          :style="{ top: tick.percent + '%' }"
        >{{ tick.label }}</span>
        <div class="album-rail-thumb" :style="{ top: railPercent + '%' }">
          <span v-if="railDragging" class="album-rail-bubble">{{ railLabel }}</span>
        </div>
      </div>
    </div>

    <MediaViewer
      :items="items"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      locate
      @close="viewerVisible = false"
      @locate="locateItem"
      @change="rememberPos"
    />
  </AppLayout>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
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
const selectMode = ref(false)
const selectedIds = reactive(new Set())
const deleting = ref(false)
const cellSize = ref(localStorage.getItem('webpan_album_cell') || '148')
const startFrom = ref(null)
const loadingNewer = ref(false)
const hasNewer = ref(false)
const stats = ref(null)
const mounts = ref([])
const timeline = ref([])
const railDragging = ref(false)
const railPercent = ref(0)
const railLabel = ref('')
let railIndex = 0
let railEl = null
let railSyncAt = 0
let railScrolled = false
let pollTimer = null
let wasScanning = false

const scanningMounts = computed(() =>
  mounts.value.filter(
    (mount) => mount.scan && ['starting', 'scanning'].includes(mount.scan.phase)
  )
)
const scanningMount = computed(() => scanningMounts.value[0] || null)
const albumMounts = computed(() => mounts.value.filter((mount) => mount.albumEnabled))

/** 扫描进度：total 是已发现的媒体数，processed 是已处理数；发现结果增长时比例会波动，属正常 */
const scanPercent = computed(() => {
  const scan = scanningMount.value?.scan
  if (!scan || !scan.total) return 0
  return Math.min(100, Math.round((scan.processed / scan.total) * 100))
})

/** 时间轴刻度：每个年月一个标记，按轨道高度抽样避免文字重叠 */
const railTicks = computed(() => {
  const list = timeline.value
  const n = list.length
  if (n <= 1) return []
  const marks = []
  let currentMonth = ''
  let prevYear = ''
  for (let i = 0; i < n; i++) {
    const month = list[i].date.slice(0, 7)
    if (month === currentMonth) continue
    currentMonth = month
    const year = month.slice(0, 4)
    marks.push({ month, index: i, yearStart: year !== prevYear })
    prevYear = year
  }
  const shown = []
  let lastPercent = -100
  for (const mark of marks) {
    const percent = (mark.index / (n - 1)) * 100
    // 年份刻度优先保留；普通月份需拉开至少 8% 轨道高度
    if (percent - lastPercent < (mark.yearStart ? 5 : 8)) continue
    shown.push({
      key: mark.month,
      percent,
      yearStart: mark.yearStart,
      label: mark.yearStart ? `${mark.month.slice(0, 4)}年` : `${Number(mark.month.slice(5, 7))}月`
    })
    lastPercent = percent
  }
  return shown
})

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
    const params = {
      limit: 200,
      kind: kind.value,
      mountId: mountFilter.value || undefined
    }
    if (cursor.value) {
      params.cursorT = cursor.value.takenAt
      params.cursorId = cursor.value.id
    } else if (startFrom.value) {
      params.from = startFrom.value.from
      if (startFrom.value.fromId) params.fromId = startFrom.value.fromId
    }
    const res = await api.get('/album/items', { params })
    items.value.push(...res.data.items)
    cursor.value = res.data.nextCursor
    hasMore.value = res.data.hasMore
  } catch (e) {
    // 已提示
  } finally {
    loading.value = false
  }
}

/** 向上加载更新的照片（光标以上的一段），并保持滚动位置不跳 */
async function loadNewer() {
  if (loadingNewer.value || !hasNewer.value || items.value.length === 0) return
  loadingNewer.value = true
  const top = items.value[0]
  const heightBefore = document.documentElement.scrollHeight
  try {
    const res = await api.get('/album/items', {
      params: {
        limit: 200,
        kind: kind.value,
        mountId: mountFilter.value || undefined,
        direction: 'newer',
        cursorT: top.takenAt,
        cursorId: top.id
      }
    })
    if (res.data.items.length > 0) {
      items.value = [...res.data.items, ...items.value]
      await nextTick()
      window.scrollBy(0, document.documentElement.scrollHeight - heightBefore)
    }
    if (!res.data.hasMore) hasNewer.value = false
  } catch (e) {
    // 已提示
  } finally {
    loadingNewer.value = false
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

async function loadTimeline() {
  try {
    const res = await api.get('/album/timeline', {
      params: { kind: kind.value, mountId: mountFilter.value || undefined }
    })
    timeline.value = res.data || []
    if (!railDragging.value) syncRailToStart()
  } catch (e) {
    // 忽略
  }
}

/** 把手位置对齐当前锚点月份（无锚点时=最新） */
function syncRailToStart() {
  if (timeline.value.length === 0) {
    railPercent.value = 0
    return
  }
  const prefix = startFrom.value?.from?.slice(0, 10)
  const index = prefix ? timeline.value.findIndex((entry) => entry.date.startsWith(prefix)) : 0
  railIndex = index >= 0 ? index : 0
  railPercent.value = railPercentForIndex(railIndex)
}

async function loadMounts() {
  try {
    const res = await api.get('/mounts')
    mounts.value = res.data
  } catch (e) {
    // 忽略
  }
  schedulePolls()
}

// 扫描中密集轮询进度；平时只留一个低频心跳，不再固定每 3 秒打一次 /mounts
const POLL_ACTIVE_MS = 2000
const POLL_IDLE_MS = 60000
let pollDelay = 0

function schedulePolls() {
  const want = scanningMounts.value.length ? POLL_ACTIVE_MS : POLL_IDLE_MS
  if (pollTimer && want === pollDelay) return
  if (pollTimer) clearInterval(pollTimer)
  pollDelay = want
  pollTimer = setInterval(() => {
    if (!document.hidden) loadMounts()
  }, want)
}

function onVisibilityChange() {
  if (!document.hidden) loadMounts()
}

function refresh() {
  if (selectMode.value) exitSelectMode()
  items.value = []
  cursor.value = null
  hasMore.value = true
  hasNewer.value = !!startFrom.value
  loadMore()
  loadStats()
  loadTimeline()
}

watch(kind, refresh)
watch(mountFilter, refresh)

function jumpToMonth(value) {
  if (!value) return
  const [y, m, d] = value.split('-')
  const label = d ? `${y}年${Number(m)}月${Number(d)}日` : `${y}年${Number(m)}月`
  startFrom.value = { from: value, label }
  clearSavedPosition()
  refresh()
}

function backToLatest() {
  startFrom.value = null
  clearSavedPosition()
  refresh()
}

// ---------- 可拖动时间轴 ----------
function dateText(date) {
  const [y, m, d] = date.split('-')
  return `${y}年${Number(m)}月${Number(d)}日`
}

/** 找到已加载列表中该日期对应的分组（按日=精确日期，按月/年=前缀） */
function findSectionForDate(date) {
  const key = group.value === 'day' ? date : group.value === 'month' ? date.slice(0, 7) : date.slice(0, 4)
  for (const section of document.querySelectorAll('.album-group')) {
    if (!section.id.startsWith('album-group-')) continue
    if (section.id.substring(12) === key) return section
  }
  return null
}

/** 该日已加载则立即滚到它的分组顶部（拖动中同步滚动，无平滑动画） */
function scrollToDate(date) {
  const section = findSectionForDate(date)
  if (!section) return false
  const top = section.getBoundingClientRect().top + window.scrollY
  window.scrollTo({ top: Math.max(0, top - 12), behavior: 'auto' })
  return true
}

function railPercentForIndex(index) {
  const n = timeline.value.length
  if (n <= 1) return 0
  return (index / (n - 1)) * 100
}

function updateRailFromEvent(event, forceScroll = false) {
  if (!railEl) return
  const rect = railEl.getBoundingClientRect()
  const percent = Math.min(100, Math.max(0, ((event.clientY - rect.top) / rect.height) * 100))
  railPercent.value = percent
  const n = timeline.value.length
  const prevIndex = railIndex
  railIndex = n <= 1 ? 0 : Math.min(n - 1, Math.max(0, Math.round((percent / 100) * (n - 1))))
  const entry = timeline.value[railIndex]
  if (!entry) return
  // 跨日才重新同步滚动，避免每帧都触发 scrollTo
  if (forceScroll || railIndex !== prevIndex) {
    railScrolled = scrollToDate(entry.date)
  }
  railLabel.value = railScrolled
    ? `${dateText(entry.date)} · ${entry.count} 张`
    : `${dateText(entry.date)} · ${entry.count} 张（松手加载）`
}

function startRailDrag(event) {
  if (timeline.value.length === 0) return
  railEl = event.currentTarget
  railDragging.value = true
  railScrolled = false
  event.preventDefault()
  updateRailFromEvent(event, true)
  window.addEventListener('pointermove', onRailMove)
  window.addEventListener('pointerup', endRailDrag, { once: true })
}

function onRailMove(event) {
  if (railDragging.value) updateRailFromEvent(event)
}

function endRailDrag() {
  window.removeEventListener('pointermove', onRailMove)
  if (!railDragging.value) return
  railDragging.value = false
  const entry = timeline.value[railIndex]
  if (!entry) return
  // 拖到最顶部 = 回到最新
  if (railIndex === 0) {
    if (startFrom.value) backToLatest()
    return
  }
  // 该日已在页面内：拖动时已同步滚动，松手无需重新加载
  if (railScrolled) return
  jumpToMonth(entry.date)
}

/** 滚动时把手跟随视口顶部所在月份（节流，拖动中不覆盖） */
function syncRailFromViewport() {
  if (railDragging.value || timeline.value.length === 0) return
  const sections = document.querySelectorAll('.album-group')
  const anchor = 150
  let key = null
  for (const section of sections) {
    if (section.getBoundingClientRect().bottom > anchor) {
      key = section.id.startsWith('album-group-') ? section.id.substring(12) : null
      break
    }
  }
  if (!key) return
  const index = timeline.value.findIndex((entry) => entry.date.startsWith(key))
  if (index >= 0 && index !== railIndex) {
    railIndex = index
    railPercent.value = railPercentForIndex(index)
  }
}

function scheduleRailSync() {
  const now = Date.now()
  if (now - railSyncAt < 200) return
  railSyncAt = now
  requestAnimationFrame(syncRailFromViewport)
}

function onCellSizeChange(value) {
  localStorage.setItem('webpan_album_cell', value)
}

// ---------- 浏览位置记忆 ----------
const POS_KEY = 'webpan_album_pos'

function rememberPos(item) {
  if (!item || !item.takenAt) return
  localStorage.setItem(POS_KEY, JSON.stringify({ takenAt: item.takenAt, id: item.id }))
}

function clearSavedPosition() {
  localStorage.removeItem(POS_KEY)
}

function restorePosition() {
  try {
    const saved = JSON.parse(localStorage.getItem(POS_KEY))
    if (saved && saved.takenAt) {
      startFrom.value = { from: saved.takenAt, fromId: saved.id, label: '上次浏览位置' }
    }
  } catch (e) {
    // 本地记录损坏时忽略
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
  if (selectMode.value) {
    toggleSelect(item)
    return
  }
  viewerIndex.value = items.value.findIndex((entry) => entry.id === item.id)
  viewerVisible.value = true
  rememberPos(item)
}

// ---------- 选择与删除 ----------
function enterSelectMode() {
  selectMode.value = true
}

function exitSelectMode() {
  selectMode.value = false
  selectedIds.clear()
}

function toggleSelect(item) {
  if (selectedIds.has(item.id)) {
    selectedIds.delete(item.id)
  } else {
    selectedIds.add(item.id)
  }
}

function selectAllLoaded() {
  for (const item of items.value) {
    selectedIds.add(item.id)
  }
}

async function deleteSelected() {
  const targets = items.value.filter((item) => selectedIds.has(item.id))
  if (targets.length === 0 || deleting.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除选中的 ${targets.length} 项？文件会移入回收站，可在回收站还原。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
    )
  } catch (e) {
    return
  }
  deleting.value = true
  let ok = 0
  for (const item of targets) {
    try {
      await api.delete('/fs', { params: { path: item.path } })
      ok++
      selectedIds.delete(item.id)
      failedIds.delete(item.id)
      items.value = items.value.filter((entry) => entry.id !== item.id)
    } catch (e) {
      // 单项失败不中断
    }
  }
  deleting.value = false
  if (ok > 0) {
    loadStats()
    ElMessage.success(`已删除 ${ok} 项${ok < targets.length ? `，${targets.length - ok} 项失败` : ''}`)
  }
  if (selectedIds.size === 0) {
    selectMode.value = false
  }
}

function onKeydown(event) {
  if (event.key === 'Escape' && selectMode.value && !deleting.value) {
    exitSelectMode()
  }
}

function onScroll() {
  const el = document.documentElement
  if (el.scrollTop < 240) {
    loadNewer()
  }
  if (el.scrollTop + window.innerHeight >= el.scrollHeight - 800) {
    loadMore()
  }
  scheduleRailSync()
}

onMounted(() => {
  document.documentElement.classList.add('hide-native-scrollbar')
  restorePosition()
  refresh()
  loadMounts()
  window.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('keydown', onKeydown)
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  document.documentElement.classList.remove('hide-native-scrollbar')
  if (pollTimer) clearInterval(pollTimer)
  window.removeEventListener('scroll', onScroll)
  window.removeEventListener('keydown', onKeydown)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>
