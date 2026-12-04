<template>
  <div v-if="visible && current" class="viewer-overlay" @click.self="emit('close')">
    <div class="viewer-topbar">
      <span class="viewer-title">{{ current.name }}</span>
      <div class="viewer-actions">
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
        :key="current.path"
        :src="contentSrc(current)"
        alt=""
      />
      <video
        v-else-if="current.kind === 'video'"
        :key="current.path"
        :src="contentSrc(current)"
        controls
        autoplay
      ></video>
      <div v-else class="viewer-unsupported">
        <p>该文件类型不支持在线预览</p>
        <el-button type="primary" @click="download">下载文件</el-button>
      </div>
      <button v-if="index < items.length - 1" class="viewer-nav next" @click.stop="next">
        <el-icon><ArrowRight /></el-icon>
      </button>
    </div>
    <div class="viewer-footer">
      <span v-if="current.takenAt">{{ formatDateTime(current.takenAt) }} · </span>
      <span>{{ index + 1 }} / {{ items.length }}</span>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { contentUrl, downloadUrl, formatDateTime } from '../api'

const props = defineProps({
  items: { type: Array, default: () => [] },
  startIndex: { type: Number, default: 0 },
  visible: { type: Boolean, default: false },
  publicToken: { type: String, default: '' }
})

const emit = defineEmits(['close'])
const index = ref(0)

watch(
  () => props.visible,
  (v) => {
    if (v) index.value = props.startIndex
  }
)

const current = computed(() => props.items[index.value])

function contentSrc(item) {
  if (props.publicToken) {
    return `/api/public/shares/${props.publicToken}/content?path=${encodeURIComponent(item.relativePath || '')}`
  }
  return item.contentUrl || contentUrl(item.path)
}

function download() {
  if (!current.value) return
  if (props.publicToken) {
    const path = current.value.relativePath || ''
    window.open(`/api/public/shares/${props.publicToken}/download?path=${encodeURIComponent(path)}`, '_blank')
  } else {
    window.open(downloadUrl(current.value.path), '_blank')
  }
}

function prev() {
  if (index.value > 0) index.value--
}

function next() {
  if (index.value < props.items.length - 1) index.value++
}

function onKey(event) {
  if (!props.visible) return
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
</style>
