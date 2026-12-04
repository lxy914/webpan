<template>
  <div v-if="visible && current" class="viewer-overlay" @click.self="emit('close')">
    <div class="viewer-topbar">
      <span class="viewer-title">{{ current.name }}</span>
      <div class="viewer-actions">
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
      <img
        v-if="current.kind === 'image'"
        :key="current.path || current.relativePath"
        :src="contentSrc(current)"
        alt=""
      />
      <video
        v-else-if="current.kind === 'video'"
        ref="mediaEl"
        :key="current.path || current.relativePath"
        :src="contentSrc(current)"
        controls
        autoplay
        @loadedmetadata="onLoadedMeta"
        @timeupdate="onTimeUpdate"
      ></video>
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
import { contentUrl, downloadUrl, formatBytes, formatDateTime, formatDuration } from '../api'

const RATES = [0.5, 0.75, 1, 1.25, 1.5, 2]

const props = defineProps({
  items: { type: Array, default: () => [] },
  startIndex: { type: Number, default: 0 },
  visible: { type: Boolean, default: false },
  publicToken: { type: String, default: '' },
  publicCode: { type: String, default: '' },
  locate: { type: Boolean, default: false }
})

const emit = defineEmits(['close', 'locate'])
const index = ref(0)
const detailVisible = ref(false)
const mediaEl = ref(null)
const rate = ref(Number(localStorage.getItem('webpan_rate')) || 1)

watch(
  () => props.visible,
  (v) => {
    if (v) {
      index.value = props.startIndex
      detailVisible.value = false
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
  const saved = Number(localStorage.getItem(progressKey(current.value)))
  if (saved > 1 && Number.isFinite(el.duration) && saved < el.duration - 3) {
    el.currentTime = saved
  }
}

let lastSavedAt = 0

function onTimeUpdate() {
  const el = mediaEl.value
  if (!el || !Number.isFinite(el.duration)) return
  const now = Date.now()
  if (now - lastSavedAt < 4000) return
  lastSavedAt = now
  if (el.currentTime > 0) {
    localStorage.setItem(progressKey(current.value), String(Math.floor(el.currentTime)))
  }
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
}

onMounted(() => window.addEventListener('keydown', onKey))
onUnmounted(() => window.removeEventListener('keydown', onKey))
</script>

<style scoped>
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
