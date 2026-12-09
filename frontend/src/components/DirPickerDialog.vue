<template>
  <el-dialog
    :model-value="modelValue"
    :title="title || '选择目录'"
    width="540px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-breadcrumb separator="/" style="margin-bottom: 12px">
      <el-breadcrumb-item>
        <a href="javascript:;" @click="goto('/')">全部</a>
      </el-breadcrumb-item>
      <el-breadcrumb-item v-for="crumb in crumbs" :key="crumb.path">
        <a href="javascript:;" @click="goto(crumb.path)">{{ crumb.label }}</a>
      </el-breadcrumb-item>
    </el-breadcrumb>

    <div class="dir-list" v-loading="loading">
      <div
        v-for="entry in dirs"
        :key="entry.path"
        class="dir-row"
        @click="goto(entry.path)"
      >
        <el-icon color="#e6a23c" :size="18"><Folder /></el-icon>
        <span class="dir-name">{{ entry.name }}</span>
        <el-icon class="dir-arrow"><ArrowRight /></el-icon>
      </div>
      <div v-if="!loading && dirs.length === 0" class="dir-empty">没有子目录</div>
    </div>

    <template #footer>
      <div class="dir-footer">
        <span class="dir-current">当前：{{ path }}</span>
        <el-button @click="emit('update:modelValue', false)">取消</el-button>
        <el-button type="primary" :disabled="!selectable" @click="confirm">
          {{ selectLabel || '选择此目录' }}
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import api from '../api'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  title: { type: String, default: '' },
  selectLabel: { type: String, default: '' },
  /** 不允许选择的路径（自身或子目录），用于移动操作排除源目录 */
  excludePath: { type: String, default: '' }
})

const emit = defineEmits(['update:modelValue', 'select'])

const path = ref('/')
const dirs = ref([])
const loading = ref(false)

const crumbs = computed(() => {
  if (path.value === '/') return []
  const parts = path.value.split('/').filter(Boolean)
  const result = []
  let acc = ''
  for (const part of parts) {
    acc += '/' + part
    result.push({ label: part, path: acc })
  }
  return result
})

const selectable = computed(() => {
  if (path.value === '/') return false
  const excluded = props.excludePath
  if (!excluded) return true
  return path.value !== excluded && !path.value.startsWith(excluded + '/')
})

async function load() {
  loading.value = true
  try {
    const res = await api.get('/fs/list', { params: { path: path.value, limit: 2000 } })
    dirs.value = res.data.entries.filter((entry) => entry.directory)
  } catch (e) {
    dirs.value = []
  } finally {
    loading.value = false
  }
}

function goto(target) {
  path.value = target
  load()
}

function confirm() {
  emit('select', path.value)
  emit('update:modelValue', false)
}

watch(
  () => props.modelValue,
  (visible) => {
    if (visible) {
      path.value = props.excludePath && props.excludePath !== '/' ? parentOf(props.excludePath) : '/'
      load()
    }
  }
)

function parentOf(vp) {
  const idx = vp.lastIndexOf('/')
  return idx <= 0 ? '/' : vp.substring(0, idx)
}
</script>

<style scoped>
.dir-list {
  border: 1px solid #e4ecfc;
  border-radius: 10px;
  min-height: 220px;
  max-height: 320px;
  overflow-y: auto;
  padding: 6px;
}

.dir-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border-radius: 6px;
  cursor: pointer;
}

.dir-row:hover {
  background: #f4f7fb;
}

.dir-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dir-arrow {
  color: #b6c2d4;
}

.dir-empty {
  text-align: center;
  color: #94a3b8;
  padding: 60px 0;
  font-size: 13px;
}

.dir-footer {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dir-current {
  flex: 1;
  text-align: left;
  color: #94a3b8;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
