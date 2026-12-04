<template>
  <img
    v-if="!failed"
    :src="url"
    :class="cls"
    loading="lazy"
    @error="failed = true"
  />
  <span v-else class="file-icon" :class="cls">
    <el-icon v-if="isVideo"><VideoPlay /></el-icon>
    <el-icon v-else><Picture /></el-icon>
  </span>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { thumbnailUrl } from '../api'

const props = defineProps({
  path: { type: String, required: true },
  kind: { type: String, default: 'image' },
  size: { type: Number, default: 400 },
  cls: { type: String, default: 'file-thumb' }
})

const failed = ref(false)
const url = computed(() => thumbnailUrl(props.path, props.size))
const isVideo = computed(() => props.kind === 'video')

watch(
  () => props.path,
  () => {
    failed.value = false
  }
)
</script>
