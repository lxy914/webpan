<template>
  <div v-if="visible && current" class="viewer-overlay" @click.self="emit('close')">
    <div class="viewer-topbar">
      <span class="viewer-title">{{ current.name }}</span>
      <div class="viewer-actions">
        <span v-if="current.kind === 'image'" class="viewer-zoom">
          <el-button text :disabled="scale <= MIN_SCALE" @click="zoomStep(-1)">
            <el-icon><ZoomOut /></el-icon>
          </el-button>
          <button type="button" class="zoom-percent" title="适应屏幕" @click="fitScreen">
            {{ zoomPercent }}%
          </button>
          <el-button text :disabled="scale >= MAX_SCALE" @click="zoomStep(1)">
            <el-icon><ZoomIn /></el-icon>
          </el-button>
          <el-button text title="原始大小 1:1" @click="actualSize">
            <el-icon><ScaleToOriginal /></el-icon>
          </el-button>
        </span>
        <el-switch
          v-if="current.kind === 'video' && !publicToken"
          v-model="autoplayNext"
          size="small"
          active-text="连播"
          @change="onAutoNextChange"
        />
        <el-select
          v-if="current.kind === 'video' || current.kind === 'audio'"
          :model-value="rate"
          size="small"
          style="width: 92px"
          @update:model-value="onRateChange"
        >
          <el-option v-for="r in RATES" :key="r" :value="r" :label="`${r}x 倍速`" />
        </el-select>
        <el-button text style="color: #dfe4ea" @click="detailVisible = !detailVisible">
          <el-icon><InfoFilled /></el-icon>
          &nbsp;详情
        </el-button>
        <el-button
          v-if="locate && !publicToken && current.path"
          text
          style="color: #dfe4ea"
          @click="emit('locate', current)"
        >
          <el-icon><FolderOpened /></el-icon>
          &nbsp;所在目录
        </el-button>
        <el-button text style="color: #dfe4ea" @click="download">
          <el-icon><Download /></el-icon>
          &nbsp;下载
        </el-button>
        <el-button text style="color: #dfe4ea" @click="emit('close')">
          <el-icon><Close /></el-icon>
        </el-button>
      </div>
    </div>
    <div class="viewer-body">
      <button v-if="index > 0" class="viewer-nav prev" @click.stop="prev">
        <el-icon><ArrowLeft /></el-icon>
      </button>
      <div
        v-if="current.kind === 'image'"
        ref="stageEl"
        class="viewer-stage"
        :class="{ zoomable: scale > MIN_SCALE, dragging }"
        @wheel.prevent="onWheel"
        @dblclick="onDblClick"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
      >
        <img
          ref="imgEl"
          :key="current.path || current.relativePath"
          :src="imageSrc(current)"
          :style="imageStyle"
          draggable="false"
          alt=""
          @load="computeFit"
        />
      </div>
      <video
        v-else-if="current.kind === 'video'"
        ref="mediaEl"
        :key="current.path || current.relativePath"
        :src="contentSrc(current)"
        controls
        autoplay
        @loadedmetadata="onLoadedMeta"
        @timeupdate="onTimeUpdate"
        @pause="saveProgress(true)"
        @ended="onEnded"
      >
        <track
          v-if="current.path && !publicToken"
          kind="subtitles"
          label="字幕"
          srclang="zh"
          :src="subtitleUrl(current)"
          default
        />
      </video>
      <div v-else-if="current.kind === 'audio'" class="viewer-audio">
        <el-icon :size="58" class="audio-icon"><Headset /></el-icon>
        <p class="audio-name">{{ current.name }}</p>
        <audio
          ref="mediaEl"
          :key="current.path || current.relativePath"
          :src="contentSrc(current)"
          controls
          autoplay
          @loadedmetadata="onLoadedMeta"
          @timeupdate="onTimeUpdate"
        ></audio>
      </div>
      <div v-else class="viewer-unsupported">
        <p>该文件类型不支持在线预览</p>
        <el-button type="primary" @click="download">下载文件</el-button>
      </div>
      <button v-if="index < items.length - 1" class="viewer-nav next" @click.stop="next">
        <el-icon><ArrowRight /></el-icon>
      </button>
    </div>

    <aside v-if="detailVisible" class="viewer-detail">
      <h4>文件详情</h4>
      <dl>
        <dt>名称</dt>
        <dd>{{ current.name }}</dd>
        <dt>类型</dt>
        <dd>{{ kindText(current.kind) }}<template v-if="current.mimeType"> · {{ current.mimeType }}</template></dd>
        <dt v-if="!current.directory">大小</dt>
        <dd v-if="!current.directory">{{ formatBytes(current.size) }}</dd>
        <template v-if="current.width && current.height">
          <dt>分辨率</dt>
          <dd>{{ current.width }} × {{ current.height }}</dd>
        </template>
        <template v-if="current.durationMs">
          <dt>时长</dt>
          <dd>{{ formatDuration(current.durationMs) }}</dd>
        </template>
        <template v-if="current.takenAt">
          <dt>拍摄时间</dt>
          <dd>{{ formatDateTime(current.takenAt) }}</dd>
        </template>
        <template v-if="current.modified">
          <dt>修改时间</dt>
          <dd>{{ formatDateTime(current.modified) }}</dd>
        </template>
        <dt>路径</dt>
        <dd class="detail-path">{{ current.path || current.relativePath || '/' }}</dd>
      </dl>
    </aside>

    <div class="viewer-footer">
      <span v-if="current.takenAt">{{ formatDateTime(current.takenAt) }} · </span>
      <span>{{ index + 1 }} / {{ items.length }}</span>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import api, { contentUrl, downloadUrl, formatBytes, formatDateTime, formatDuration, viewUrl } from '../api'

const RATES = [0.5, 0.75, 1, 1.25, 1.5, 2]

/** 图片缩放范围：1 = 适应屏幕（不变换），最大放大到适应尺寸的 8 倍 */
const MIN_SCALE = 1
const MAX_SCALE = 8
/** 双击放大到的倍数 */
const DBLCLICK_SCALE = 2.5

const props = defineProps({
  items: { type: Array, default: () => [] },
  startIndex: { type: Number, default: 0 },
  visible: { type: Boolean, default: false },
  publicToken: { type: String, default: '' },
  publicCode: { type: String, default: '' },
  locate: { type: Boolean, default: false }
})

const emit = defineEmits(['close', 'locate', 'change'])
const index = ref(0)
const detailVisible = ref(false)
const mediaEl = ref(null)
const rate = ref(Number(localStorage.getItem('webpan_rate')) || 1)
const autoplayNext = ref(localStorage.getItem('webpan_autonext') !== '0')

// ---- 图片缩放与拖动 ----
const stageEl = ref(null)
const imgEl = ref(null)
/** 相对“适应屏幕”尺寸的倍数 */
const scale = ref(MIN_SCALE)
const tx = ref(0)
const ty = ref(0)
/** 适应屏幕时的显示像素 / 原图像素，用于换算百分比与 1:1 */
const fitRatio = ref(1)
const dragging = ref(false)
/** 当前按下的指针（支持双指捻合） */
const pointers = new Map()
let dragState = null
let pinchState = null

const zoomPercent = computed(() => Math.max(1, Math.round(scale.value * fitRatio.value * 100)))
const imageStyle = computed(() => ({
  transform: `translate3d(${tx.value}px, ${ty.value}px, 0) scale(${scale.value})`
}))

watch(index, () => {
  resetView()
  // 换图后等新的 load 事件重新测量，避免沿用上一张的百分比
  fitRatio.value = 1
  if (props.visible) emit('change', current.value)
})

watch(
  () => props.visible,
  (v) => {
    if (v) {
      index.value = props.startIndex
      detailVisible.value = false
      resetView()
    }
  }
)

const current = computed(() => props.items[index.value])

function contentSrc(item) {
  const key = item.path || item.relativePath || ''
  if (props.publicToken) {
    let url = `/api/public/shares/${props.publicToken}/content?path=${encodeURIComponent(key)}`
    if (props.publicCode) url += `&code=${encodeURIComponent(props.publicCode)}`
    return url
  }
  return item.contentUrl || contentUrl(key)
}

/**
 * 图片走 /view：后端会嗅探真实格式。
 * 扩展名会说谎（扫到的库里有 .png 其实是 HEIC），而 Chromium/Firefox 不解 HEIC，
 * 直接指原文件就是“缩略图正常、点开放大一片空白”。
 */
function imageSrc(item) {
  const key = item.path || item.relativePath || ''
  if (props.publicToken) {
    let url = `/api/public/shares/${props.publicToken}/view?path=${encodeURIComponent(key)}`
    if (props.publicCode) url += `&code=${encodeURIComponent(props.publicCode)}`
    return url
  }
  return viewUrl(key)
}

function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value))
}

/** 记录“适应屏幕”时图片的显示比例，百分比与 1:1 都靠它换算 */
function computeFit() {
  const img = imgEl.value
  if (!img || !img.naturalWidth || !img.clientWidth) return
  fitRatio.value = img.clientWidth / img.naturalWidth
  clampPan()
}

function resetView() {
  scale.value = MIN_SCALE
  tx.value = 0
  ty.value = 0
  dragging.value = false
  dragState = null
  pinchState = null
  pointers.clear()
}

/** 限制平移到图片边界内：图片比舞台小的方向不允许拖动 */
function clampPan() {
  const stage = stageEl.value
  const img = imgEl.value
  if (!stage || !img) return
  const maxX = Math.max(0, (img.clientWidth * scale.value - stage.clientWidth) / 2)
  const maxY = Math.max(0, (img.clientHeight * scale.value - stage.clientHeight) / 2)
  tx.value = clamp(tx.value, -maxX, maxX)
  ty.value = clamp(ty.value, -maxY, maxY)
}

/**
 * 以屏幕焦点（不传则围绕中心）缩放：焦点下的画面保持不动，
 * 否则滚轮/双击放大后看到的位置会跑出视野。
 */
function applyScale(next, focusX, focusY) {
  const stage = stageEl.value
  if (!stage) return
  const target = clamp(next, MIN_SCALE, MAX_SCALE)
  const k = target / scale.value
  if (Math.abs(k - 1) < 0.001) return
  let dx = 0
  let dy = 0
  if (focusX != null && focusY != null) {
    const rect = stage.getBoundingClientRect()
    dx = focusX - (rect.left + rect.width / 2)
    dy = focusY - (rect.top + rect.height / 2)
  }
  tx.value = tx.value + (dx - tx.value) * (1 - k)
  ty.value = ty.value + (dy - ty.value) * (1 - k)
  scale.value = target
  clampPan()
}

function fitScreen() {
  resetView()
}

/** 1:1 显示：把缩放倍率换算成原图像素尺寸 */
function actualSize() {
  if (!fitRatio.value) return
  applyScale(1 / fitRatio.value, null, null)
}

function zoomStep(direction) {
  const rect = stageEl.value?.getBoundingClientRect()
  const cx = rect ? rect.left + rect.width / 2 : null
  const cy = rect ? rect.top + rect.height / 2 : null
  applyScale(scale.value * (direction > 0 ? 1.4 : 1 / 1.4), cx, cy)
}

function onWheel(event) {
  if (!imgEl.value) return
  // deltaMode: 0 像素、1 行、2 页；触控板捻合也会发 wheel（带 ctrlKey）
  const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 100 : 1
  const delta = event.deltaY * unit
  applyScale(scale.value * Math.exp(-delta * 0.0015), event.clientX, event.clientY)
}

/** 双击：适应屏幕时放大约 2.5 倍，已放大则还原 */
function onDblClick(event) {
  if (scale.value > MIN_SCALE) {
    resetView()
    return
  }
  applyScale(DBLCLICK_SCALE, event.clientX, event.clientY)
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y)
}

function onPointerDown(event) {
  if (event.pointerType === 'mouse' && event.button !== 0) return
  try {
    stageEl.value?.setPointerCapture(event.pointerId)
  } catch (e) {
    // 个别浏览器对已释放的指针会抛错，不影响后续手势
  }
  pointers.set(event.pointerId, { x: event.clientX, y: event.clientY })
  if (pointers.size === 2) {
    // 第二根手指按下：从拖动切成捻合缩放
    dragState = null
    const [a, b] = [...pointers.values()]
    pinchState = {
      dist: distance(a, b),
      scale: scale.value,
      tx: tx.value,
      ty: ty.value
    }
  } else if (pointers.size === 1 && scale.value > MIN_SCALE) {
    dragState = { startX: event.clientX, startY: event.clientY, tx: tx.value, ty: ty.value }
    dragging.value = true
  }
}

function onPointerMove(event) {
  if (!pointers.has(event.pointerId)) return
  pointers.set(event.pointerId, { x: event.clientX, y: event.clientY })
  if (pinchState && pointers.size === 2) {
    const [a, b] = [...pointers.values()]
    const stage = stageEl.value
    const dist = distance(a, b)
    if (!stage || dist <= 0 || pinchState.dist <= 0) return
    const target = clamp(pinchState.scale * (dist / pinchState.dist), MIN_SCALE, MAX_SCALE)
    const rect = stage.getBoundingClientRect()
    const k = target / pinchState.scale
    const dx = (a.x + b.x) / 2 - (rect.left + rect.width / 2)
    const dy = (a.y + b.y) / 2 - (rect.top + rect.height / 2)
    tx.value = pinchState.tx + (dx - pinchState.tx) * (1 - k)
    ty.value = pinchState.ty + (dy - pinchState.ty) * (1 - k)
    scale.value = target
    clampPan()
    return
  }
  if (dragState) {
    tx.value = dragState.tx + (event.clientX - dragState.startX)
    ty.value = dragState.ty + (event.clientY - dragState.startY)
    clampPan()
  }
}

function onPointerUp(event) {
  pointers.delete(event.pointerId)
  if (pointers.size < 2) pinchState = null
  if (pointers.size === 0) {
    dragState = null
    dragging.value = false
    return
  }
  // 双指松开后剩下的手指继续拖动
  const [rest] = [...pointers.values()]
  if (scale.value > MIN_SCALE) {
    dragState = { startX: rest.x, startY: rest.y, tx: tx.value, ty: ty.value }
    dragging.value = true
  }
}

function download() {
  if (!current.value) return
  if (props.publicToken) {
    const path = current.value.relativePath || current.value.path || ''
    let url = `/api/public/shares/${props.publicToken}/download?path=${encodeURIComponent(path)}`
    if (props.publicCode) url += `&code=${encodeURIComponent(props.publicCode)}`
    window.open(url, '_blank')
  } else {
    window.open(downloadUrl(current.value.path), '_blank')
  }
}

function progressKey(item) {
  if (!item) return ''
  const key = item.path || item.relativePath || item.name
  return `webpan_progress:${props.publicToken ? props.publicToken + ':' : ''}${key}`
}

function onLoadedMeta() {
  const el = mediaEl.value
  if (!el) return
  el.playbackRate = rate.value
  const item = current.value
  if (!item) return
  const applyProgress = (saved) => {
    if (saved > 1 && Number.isFinite(el.duration) && saved < el.duration - 3) {
      el.currentTime = saved
    }
  }
  const local = Number(localStorage.getItem(progressKey(item)))
  if (props.publicToken || !item.path) {
    applyProgress(local)
    return
  }
  // 服务端进度优先，间隔期内退回本地记录
  const path = item.path
  api
    .get('/playback', { params: { path } })
    .then((res) => {
      if (current.value?.path !== path) return
      applyProgress(Number(res.data?.positionMs) || local)
    })
    .catch(() => {
      if (current.value?.path === path) applyProgress(local)
    })
}

let lastSavedAt = 0

function saveProgress(force) {
  const el = mediaEl.value
  if (!el || !Number.isFinite(el.duration)) return
  const now = Date.now()
  if (!force && now - lastSavedAt < 4000) return
  lastSavedAt = now
  const item = current.value
  if (!item || el.currentTime <= 0) return
  localStorage.setItem(progressKey(item), String(Math.floor(el.currentTime)))
  if (props.publicToken || !item.path) return
  api
    .post('/playback', {
      path: item.path,
      positionMs: Math.round(el.currentTime * 1000),
      durationMs: Math.round(el.duration * 1000)
    })
    .catch(() => {
      // 进度同步失败不影响播放
    })
}

function onTimeUpdate() {
  saveProgress(false)
}

function onEnded() {
  const item = current.value
  if (item) {
    localStorage.removeItem(progressKey(item))
    if (!props.publicToken && item.path) {
      // 看完后清除进度，下次从头播放
      api.post('/playback', { path: item.path, positionMs: 0 }).catch(() => {})
    }
  }
  if (autoplayNext.value && index.value < props.items.length - 1) {
    next()
  }
}

function onAutoNextChange(value) {
  localStorage.setItem('webpan_autonext', value ? '1' : '0')
}

function subtitleUrl(item) {
  return `/api/fs/subtitle?path=${encodeURIComponent(item.path)}`
}

function onRateChange(value) {
  rate.value = value
  localStorage.setItem('webpan_rate', String(value))
  if (mediaEl.value) mediaEl.value.playbackRate = value
}

function kindText(kind) {
  if (kind === 'image') return '图片'
  if (kind === 'video') return '视频'
  if (kind === 'audio') return '音频'
  return kind || '文件'
}

function prev() {
  if (index.value > 0) index.value--
}

function next() {
  if (index.value < props.items.length - 1) index.value++
}

function onKey(event) {
  if (!props.visible) return
  const tag = (event.target?.tagName || '').toLowerCase()
  if (tag === 'input' || tag === 'textarea' || tag === 'select') return
  if (event.key === 'Escape') emit('close')
  else if (event.key === 'ArrowLeft') prev()
  else if (event.key === 'ArrowRight') next()
  else if (current.value?.kind === 'image') {
    if (event.key === '+' || event.key === '=') zoomStep(1)
    else if (event.key === '-' || event.key === '_') zoomStep(-1)
    else if (event.key === '0') fitScreen()
  }
}

function onResize() {
  computeFit()
  clampPan()
}

onMounted(() => {
  window.addEventListener('keydown', onKey)
  window.addEventListener('resize', onResize)
})
onUnmounted(() => {
  window.removeEventListener('keydown', onKey)
  window.removeEventListener('resize', onResize)
})
</script>

<style scoped>
.viewer-topbar :deep(.el-switch__label) {
  color: #dfe4ea;
}

.viewer-zoom {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.viewer-zoom :deep(.el-button) {
  width: 28px;
  height: 28px;
  padding: 0;
  margin-left: 0;
  color: #dfe4ea;
}

.viewer-zoom :deep(.el-button.is-disabled) {
  color: #64707f;
}

.viewer-zoom .zoom-percent {
  min-width: 46px;
  border: none;
  background: none;
  color: #dfe4ea;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
  padding: 4px 2px;
  cursor: pointer;
}

.viewer-zoom .zoom-percent:hover {
  color: #fff;
  text-decoration: underline;
}

.viewer-stage {
  flex: 1;
  align-self: stretch;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  /* 交给指针事件自己处理：否则移动端双指会触发页面级缩放 */
  touch-action: none;
  user-select: none;
}

.viewer-stage img {
  will-change: transform;
}

.viewer-stage.zoomable {
  cursor: grab;
}

.viewer-stage.dragging {
  cursor: grabbing;
}

.viewer-stage.zoomable img {
  cursor: inherit;
}

@media (max-width: 640px) {
  /* 窄屏按钮太挤，双指捻合/双击已经够用 */
  .viewer-zoom {
    display: none;
  }
}

.viewer-unsupported {
  color: #cfd8e3;
  text-align: center;
}

.viewer-audio {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 18px;
  color: #dfe4ea;
}

.viewer-audio .audio-icon {
  color: #9b59b6;
}

.viewer-audio .audio-name {
  margin: 0;
  max-width: 70vw;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.viewer-audio audio {
  width: min(520px, 80vw);
}

.viewer-detail {
  position: absolute;
  top: 56px;
  right: 0;
  bottom: 44px;
  width: 290px;
  z-index: 5;
  background: rgba(22, 26, 33, 0.94);
  border-left: 1px solid rgba(255, 255, 255, 0.08);
  color: #cfd8e3;
  padding: 16px 18px;
  overflow-y: auto;
}

.viewer-detail h4 {
  margin: 0 0 12px;
  font-size: 14px;
  color: #fff;
}

.viewer-detail dl {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
}

.viewer-detail dt {
  color: #8b95a3;
  margin-top: 10px;
}

.viewer-detail dd {
  margin: 2px 0 0;
  word-break: break-all;
}

.viewer-detail .detail-path {
  font-family: 'Cascadia Code', Consolas, monospace;
  font-size: 11.5px;
  color: #aab6c4;
}
</style>
