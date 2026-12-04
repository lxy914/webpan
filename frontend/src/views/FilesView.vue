<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <div>
          <el-breadcrumb separator="/">
            <el-breadcrumb-item :to="{ path: '/files' }">全部文件</el-breadcrumb-item>
            <el-breadcrumb-item
              v-for="crumb in crumbs"
              :key="crumb.path"
              :to="{ path: '/files', query: { path: crumb.path } }"
            >
              {{ crumb.label }}
            </el-breadcrumb-item>
          </el-breadcrumb>
        </div>
        <div class="page-actions">
          <el-button @click="load" :loading="loading">
            <el-icon><Refresh /></el-icon>
            刷新
          </el-button>
          <el-button @click="openMkdir">
            <el-icon><FolderAdd /></el-icon>
            新建文件夹
          </el-button>
          <el-upload
            multiple
            :show-file-list="false"
            :http-request="handleUploadRequest"
          >
            <el-button type="primary">
              <el-icon><Upload /></el-icon>
              上传
            </el-button>
          </el-upload>
        </div>
      </div>

      <el-progress
        v-if="uploading"
        :percentage="uploadPercent"
        :stroke-width="6"
        style="margin-bottom: 12px"
      />

      <el-table
        :data="data.entries"
        v-loading="loading"
        row-class-name="file-row"
        empty-text="这里空空如也，拖拽文件到这里即可上传"
        @row-click="openEntry"
      >
        <el-table-column label="名称" min-width="300">
          <template #default="{ row }">
            <div class="file-name-cell">
              <ThumbImage
                v-if="!row.directory && row.kind"
                :path="row.path"
                :kind="row.kind"
                :size="96"
              />
              <span v-else class="file-icon" :style="{ color: iconColor(row) }">
                <el-icon :size="24"><component :is="iconOf(row)" /></el-icon>
              </span>
              <span class="name-text">{{ row.name }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="110" align="right">
          <template #default="{ row }">
            {{ row.directory ? '-' : formatBytes(row.size) }}
          </template>
        </el-table-column>
        <el-table-column label="修改时间" width="180">
          <template #default="{ row }">{{ formatDateTime(row.modified) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="250" align="right">
          <template #default="{ row }">
            <el-button v-if="!row.directory" text type="primary" size="small" @click.stop="download(row)">
              下载
            </el-button>
            <el-button text type="primary" size="small" @click.stop="openShare(row)">
              分享
            </el-button>
            <el-button text size="small" @click.stop="openRename(row)">重命名</el-button>
            <el-button text type="danger" size="small" @click.stop="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="dragOver" class="drop-mask">松开鼠标上传到 {{ currentPath }}</div>

    <!-- 新建文件夹 -->
    <el-dialog v-model="mkdirVisible" title="新建文件夹" width="420px">
      <el-input v-model="mkdirName" placeholder="文件夹名称" @keyup.enter="doMkdir" />
      <template #footer>
        <el-button @click="mkdirVisible = false">取消</el-button>
        <el-button type="primary" :loading="mkdirLoading" @click="doMkdir">创建</el-button>
      </template>
    </el-dialog>

    <!-- 重命名 -->
    <el-dialog v-model="renameVisible" title="重命名" width="420px">
      <el-input v-model="renameName" placeholder="新名称" @keyup.enter="doRename" />
      <template #footer>
        <el-button @click="renameVisible = false">取消</el-button>
        <el-button type="primary" :loading="renameLoading" @click="doRename">确定</el-button>
      </template>
    </el-dialog>

    <!-- 分享 -->
    <el-dialog v-model="shareVisible" title="创建分享链接" width="460px">
      <template v-if="!shareLink">
        <el-form label-width="80px">
          <el-form-item label="文件">{{ shareTarget?.name }}</el-form-item>
          <el-form-item label="有效期">
            <el-select v-model="shareExpire" style="width: 100%">
              <el-option :value="0" label="永久有效" />
              <el-option :value="24" label="1 天" />
              <el-option :value="168" label="7 天" />
              <el-option :value="720" label="30 天" />
            </el-select>
          </el-form-item>
        </el-form>
        <div style="text-align: right">
          <el-button @click="shareVisible = false">取消</el-button>
          <el-button type="primary" :loading="creatingShare" @click="doCreateShare">创建分享</el-button>
        </div>
      </template>
      <template v-else>
        <el-input :model-value="shareLink" readonly>
          <template #append>
            <el-button @click="copyShareLink">复制</el-button>
          </template>
        </el-input>
        <p style="color: #909399; font-size: 12px; margin-top: 10px">
          任何拿到链接的人都可以访问该内容，请谨慎分享。
        </p>
      </template>
    </el-dialog>

    <MediaViewer
      :items="viewerItems"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      @close="viewerVisible = false"
    />
  </AppLayout>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppLayout from '../layout/AppLayout.vue'
import ThumbImage from '../components/ThumbImage.vue'
import MediaViewer from '../components/MediaViewer.vue'
import api, {
  contentUrl,
  copyText,
  downloadUrl,
  formatBytes,
  formatDateTime
} from '../api'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const data = ref({ entries: [], mountName: '' })
const uploading = ref(false)
const uploadPercent = ref(0)

const mkdirVisible = ref(false)
const mkdirName = ref('')
const mkdirLoading = ref(false)

const renameVisible = ref(false)
const renameTarget = ref(null)
const renameName = ref('')
const renameLoading = ref(false)

const shareVisible = ref(false)
const shareTarget = ref(null)
const shareExpire = ref(0)
const shareLink = ref('')
const creatingShare = ref(false)

const viewerVisible = ref(false)
const viewerItems = ref([])
const viewerIndex = ref(0)

const currentPath = computed(() => route.query.path || '/')

const crumbs = computed(() => {
  const path = currentPath.value
  if (path === '/') return []
  const parts = path.split('/').filter(Boolean)
  const result = []
  let acc = ''
  for (const part of parts) {
    acc += '/' + part
    result.push({ label: part, path: acc })
  }
  return result
})

const mediaEntries = computed(() =>
  data.value.entries.filter((entry) => !entry.directory && entry.kind)
)

async function load() {
  loading.value = true
  try {
    const res = await api.get('/fs/list', { params: { path: currentPath.value } })
    data.value = res.data
  } catch (e) {
    // 错误提示由拦截器处理
  } finally {
    loading.value = false
  }
}

watch(currentPath, load, { immediate: true })

function openEntry(row) {
  if (row.directory) {
    router.push({ path: '/files', query: { path: row.path } })
    return
  }
  if (row.kind === 'image' || row.kind === 'video') {
    const items = mediaEntries.value
    viewerItems.value = items
    viewerIndex.value = items.findIndex((entry) => entry.path === row.path)
    viewerVisible.value = true
    return
  }
  window.open(contentUrl(row.path), '_blank')
}

function download(row) {
  window.open(downloadUrl(row.path), '_blank')
}

function iconOf(row) {
  if (row.directory) return 'Folder'
  const ext = (row.name.split('.').pop() || '').toLowerCase()
  if (row.kind === 'image') return 'Picture'
  if (row.kind === 'video') return 'VideoPlay'
  if (['mp3', 'flac', 'wav', 'aac', 'm4a'].includes(ext)) return 'Headset'
  if (['zip', 'rar', '7z', 'tar', 'gz'].includes(ext)) return 'Box'
  if (['txt', 'md', 'json'].includes(ext)) return 'Memo'
  return 'Document'
}

function iconColor(row) {
  if (row.directory) return '#e6a23c'
  if (row.kind === 'image') return '#67c23a'
  if (row.kind === 'video') return '#409eff'
  return '#909399'
}

// ---------- 上传 ----------
async function uploadFiles(files) {
  if (!files.length) return
  for (const file of files) {
    const form = new FormData()
    form.append('files', file)
    uploading.value = true
    uploadPercent.value = 0
    try {
      await api.post('/fs/upload', form, {
        params: { path: currentPath.value },
        onUploadProgress: (event) => {
          if (event.total) {
            uploadPercent.value = Math.round((event.loaded / event.total) * 100)
          }
        }
      })
    } catch (e) {
      // 单个文件失败不阻断后续文件
    }
  }
  uploading.value = false
  uploadPercent.value = 0
  load()
}

function handleUploadRequest(option) {
  uploadFiles([option.file])
    .then(() => option.onSuccess?.())
    .catch(() => option.onError?.())
}

const dragOver = ref(false)
let dragDepth = 0

function hasFiles(event) {
  return Array.from(event.dataTransfer?.types || []).includes('Files')
}

function onWindowDragEnter(event) {
  if (!hasFiles(event) || !event.target?.closest?.('.page')) return
  dragDepth++
  dragOver.value = true
}

function onWindowDragLeave(event) {
  if (!hasFiles(event)) return
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragOver.value = false
}

function onWindowDragOver(event) {
  if (hasFiles(event)) event.preventDefault()
}

function onWindowDrop(event) {
  if (!hasFiles(event)) return
  event.preventDefault()
  dragDepth = 0
  dragOver.value = false
  if (!event.target?.closest?.('.page')) return
  uploadFiles(Array.from(event.dataTransfer.files || []))
}

onMounted(() => {
  window.addEventListener('dragenter', onWindowDragEnter)
  window.addEventListener('dragleave', onWindowDragLeave)
  window.addEventListener('dragover', onWindowDragOver)
  window.addEventListener('drop', onWindowDrop)
})

onUnmounted(() => {
  window.removeEventListener('dragenter', onWindowDragEnter)
  window.removeEventListener('dragleave', onWindowDragLeave)
  window.removeEventListener('dragover', onWindowDragOver)
  window.removeEventListener('drop', onWindowDrop)
})

// ---------- 新建文件夹 ----------
function openMkdir() {
  mkdirName.value = ''
  mkdirVisible.value = true
}

async function doMkdir() {
  if (!mkdirName.value.trim()) {
    ElMessage.warning('请输入文件夹名称')
    return
  }
  mkdirLoading.value = true
  try {
    await api.post('/fs/mkdir', { path: currentPath.value, name: mkdirName.value.trim() })
    mkdirVisible.value = false
    ElMessage.success('创建成功')
    load()
  } catch (e) {
    // 已提示
  } finally {
    mkdirLoading.value = false
  }
}

// ---------- 重命名 ----------
function openRename(row) {
  renameTarget.value = row
  renameName.value = row.name
  renameVisible.value = true
}

async function doRename() {
  const name = renameName.value.trim()
  if (!name) {
    ElMessage.warning('请输入新名称')
    return
  }
  if (name === renameTarget.value.name) {
    renameVisible.value = false
    return
  }
  renameLoading.value = true
  try {
    await api.post('/fs/rename', { path: renameTarget.value.path, newName: name })
    renameVisible.value = false
    ElMessage.success('重命名成功')
    load()
  } catch (e) {
    // 已提示
  } finally {
    renameLoading.value = false
  }
}

// ---------- 删除 ----------
async function remove(row) {
  const extra = row.directory ? '及其中全部内容（不可恢复）' : '（不可恢复）'
  try {
    await ElMessageBox.confirm(`确定删除「${row.name}」${extra}？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      confirmButtonClass: 'el-button--danger'
    })
  } catch (e) {
    return
  }
  try {
    await api.delete('/fs', { params: { path: row.path } })
    ElMessage.success('已删除')
    load()
  } catch (e) {
    // 已提示
  }
}

// ---------- 分享 ----------
function openShare(row) {
  shareTarget.value = row
  shareLink.value = ''
  shareExpire.value = 0
  shareVisible.value = true
}

async function doCreateShare() {
  creatingShare.value = true
  try {
    const res = await api.post('/shares', {
      path: shareTarget.value.path,
      expiresInHours: shareExpire.value || null
    })
    shareLink.value = `${window.location.origin}/s/${res.data.token}`
  } catch (e) {
    // 已提示
  } finally {
    creatingShare.value = false
  }
}

async function copyShareLink() {
  const ok = await copyText(shareLink.value)
  if (ok) {
    ElMessage.success('链接已复制')
  } else {
    ElMessage.warning('复制失败，请手动复制')
  }
}
</script>
