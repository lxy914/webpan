<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <div>
          <el-breadcrumb v-if="!searchMode" separator="/">
            <el-breadcrumb-item :to="{ path: '/files' }">全部文件</el-breadcrumb-item>
            <el-breadcrumb-item
              v-for="crumb in crumbs"
              :key="crumb.path"
              :to="{ path: '/files', query: { path: crumb.path } }"
            >
              {{ crumb.label }}
            </el-breadcrumb-item>
          </el-breadcrumb>
          <div v-else class="search-head">
            <span>搜索「{{ activeKeyword }}」共 {{ searchResults.length }} 项</span>
            <el-button text type="primary" size="small" @click="clearSearch">清除搜索</el-button>
          </div>
        </div>
        <div class="page-actions">
          <el-button @click="refreshAll" :loading="loading">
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

      <div class="file-toolbar">
        <el-input
          v-model="keyword"
          class="file-search"
          placeholder="搜索文件名（全盘）"
          clearable
          @keyup.enter="doSearch"
          @clear="clearSearch"
        >
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
        </el-input>
        <span v-if="!searchMode && data.mountName" class="mount-hint">
          {{ data.mountName }}<template v-if="data.total !== undefined"> · {{ data.total }} 项</template>
        </span>
        <div style="flex: 1"></div>
        <template v-if="selection.length > 0">
          <span class="selection-hint">已选 {{ selection.length }} 项</span>
          <el-button size="small" @click="openBatchMove">
            <el-icon><Rank /></el-icon>
            移动
          </el-button>
          <el-button size="small" @click="batchDownload">
            <el-icon><Download /></el-icon>
            打包下载
          </el-button>
          <el-button size="small" type="danger" plain @click="batchDelete">
            <el-icon><Delete /></el-icon>
            删除
          </el-button>
          <el-button size="small" text @click="clearSelection">取消选择</el-button>
        </template>
      </div>

      <!-- 上传队列 -->
      <div v-if="uploadTasks.length > 0" class="upload-panel">
        <div class="upload-panel-head">
          <span>上传队列（完成 {{ doneUploadCount }} / {{ uploadTasks.length }}）</span>
          <a v-if="!uploading" href="javascript:;" @click="clearDoneTasks">清除记录</a>
        </div>
        <div v-for="task in uploadTasks" :key="task.uid" class="upload-task">
          <span class="task-name" :title="task.name">{{ task.name }}</span>
          <el-progress
            class="task-progress"
            :percentage="task.percent"
            :status="task.status === 'error' ? 'exception' : task.status === 'done' ? 'success' : undefined"
            :stroke-width="4"
          />
          <span class="task-status" :class="{ error: task.status === 'error' }">
            {{ taskStatusText(task) }}
          </span>
        </div>
      </div>

      <el-table
        ref="tableRef"
        class="wp-table"
        :data="rows"
        v-loading="loading"
        row-class-name="file-row"
        :empty-text="searchMode ? '没有匹配的文件' : '这里空空如也，拖拽文件到这里即可上传'"
        @row-click="onRowClick"
        @selection-change="onSelectionChange"
      >
        <el-table-column type="selection" width="42" :selectable="canSelect" />
        <el-table-column label="名称" min-width="300">
          <template #default="{ row }">
            <div class="file-name-cell">
              <ThumbImage
                v-if="!row.directory && ['image', 'video'].includes(row.kind)"
                :path="row.path"
                :kind="row.kind"
                :size="96"
              />
              <span v-else class="file-icon" :style="{ color: iconColor(row) }">
                <el-icon :size="24"><component :is="iconOf(row)" /></el-icon>
              </span>
              <span class="name-text">{{ row.name }}</span>
              <el-tag v-if="row.directory && currentPath === '/'" size="small" type="info" effect="plain">
                挂载
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-if="searchMode" label="位置" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ locationOf(row.path) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="110" align="right">
          <template #default="{ row }">
            {{ row.directory ? '-' : formatBytes(row.size) }}
          </template>
        </el-table-column>
        <el-table-column label="修改时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.modified || row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="currentPath === '/' ? 190 : 330" align="right">
          <template #default="{ row }">
            <el-button v-if="!row.directory" text type="primary" size="small" @click.stop="download(row)">
              下载
            </el-button>
            <el-button text type="primary" size="small" @click.stop="openShare(row)">
              分享
            </el-button>
            <template v-if="currentPath !== '/'">
              <el-button text size="small" @click.stop="openMove(row)">移动</el-button>
              <el-button text size="small" @click.stop="openRename(row)">重命名</el-button>
              <el-button text type="danger" size="small" @click.stop="remove(row)">删除</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!searchMode && hasMore" class="load-more">
        <el-button :loading="loadingMore" @click="loadMore">
          加载更多（已加载 {{ rows.length }} / {{ data.total }}）
        </el-button>
      </div>

      <div v-if="!searchMode && !hasMore && data.total > 500" class="load-more muted">
        共 {{ data.total }} 项，已全部加载
      </div>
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

    <!-- 移动 -->
    <DirPickerDialog
      v-model="moveVisible"
      :title="moveTargets.length > 1 ? `移动 ${moveTargets.length} 项` : '移动'"
      select-label="移动到这里"
      :exclude-path="moveExclude"
      @select="doMove"
    />

    <!-- 分享 -->
    <el-dialog v-model="shareVisible" title="创建分享链接" width="480px">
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
          <el-form-item label="提取码">
            <el-input
              v-model="shareCode"
              placeholder="可选，留空则无需提取码"
              maxlength="20"
              show-word-limit
            />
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
        <p v-if="shareCode.trim()" class="dialog-tip">提取码：<b>{{ shareCode.trim() }}</b>（访问时需输入）</p>
        <p class="dialog-tip">任何拿到链接的人都可以访问该内容，请谨慎分享。</p>
        <div style="text-align: right; margin-top: 8px">
          <el-button @click="shareVisible = false">关闭</el-button>
        </div>
      </template>
    </el-dialog>

    <!-- PDF 预览 -->
    <el-dialog v-model="pdfVisible" :title="pdfName" width="82%" top="3vh" destroy-on-close>
      <iframe v-if="pdfVisible" :src="pdfUrl" class="pdf-frame"></iframe>
    </el-dialog>

    <!-- 文本预览 -->
    <el-dialog v-model="textVisible" :title="textName" width="72%" top="6vh" destroy-on-close>
      <pre v-loading="textLoading" class="text-preview">{{ textContent }}</pre>
    </el-dialog>

    <MediaViewer
      :items="viewerItems"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      locate
      @close="viewerVisible = false"
      @locate="locateEntry"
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
import DirPickerDialog from '../components/DirPickerDialog.vue'
import api, {
  contentUrl,
  copyText,
  downloadUrl,
  formatBytes,
  formatDateTime,
  zipUrl
} from '../api'

const route = useRoute()
const router = useRouter()

const PAGE_SIZE = 200
const TEXT_EXTS = new Set([
  'txt', 'md', 'markdown', 'json', 'log', 'csv', 'xml', 'yml', 'yaml', 'ini', 'conf',
  'properties', 'js', 'mjs', 'ts', 'vue', 'java', 'py', 'sh', 'bat', 'ps1', 'css',
  'scss', 'html', 'htm', 'sql', 'toml', 'gitignore', 'env'
])

const loading = ref(false)
const loadingMore = ref(false)
const tableRef = ref(null)
const data = ref({ entries: [], mountName: '', total: 0, hasMore: false })
const listOffset = ref(0)
const hasMore = ref(false)

const keyword = ref('')
const activeKeyword = ref('')
const searchMode = ref(false)
const searchResults = ref([])

const selection = ref([])

const mkdirVisible = ref(false)
const mkdirName = ref('')
const mkdirLoading = ref(false)

const renameVisible = ref(false)
const renameTarget = ref(null)
const renameName = ref('')
const renameLoading = ref(false)

const moveVisible = ref(false)
const moveTargets = ref([])
const moveExclude = ref('')

const shareVisible = ref(false)
const shareTarget = ref(null)
const shareExpire = ref(0)
const shareCode = ref('')
const shareLink = ref('')
const creatingShare = ref(false)

const pdfVisible = ref(false)
const pdfUrl = ref('')
const pdfName = ref('')

const textVisible = ref(false)
const textName = ref('')
const textContent = ref('')
const textLoading = ref(false)

const viewerVisible = ref(false)
const viewerItems = ref([])
const viewerIndex = ref(0)

const currentPath = computed(() => route.query.path || '/')
const rows = computed(() => (searchMode.value ? searchResults.value : data.value.entries))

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
  rows.value.filter((entry) => !entry.directory && ['image', 'video', 'audio'].includes(entry.kind))
)

// ---------- 列表加载 ----------
async function load() {
  loading.value = true
  try {
    const res = await api.get('/fs/list', {
      params: { path: currentPath.value, offset: 0, limit: PAGE_SIZE }
    })
    data.value = res.data
    listOffset.value = res.data.entries.length
    hasMore.value = res.data.hasMore
    clearSelection()
  } catch (e) {
    // 错误提示由拦截器处理
  } finally {
    loading.value = false
  }
}

async function loadMore() {
  if (loadingMore.value) return
  loadingMore.value = true
  try {
    const res = await api.get('/fs/list', {
      params: { path: currentPath.value, offset: listOffset.value, limit: PAGE_SIZE }
    })
    data.value.entries.push(...res.data.entries)
    listOffset.value += res.data.entries.length
    hasMore.value = res.data.hasMore
  } catch (e) {
    // 已提示
  } finally {
    loadingMore.value = false
  }
}

function refreshAll() {
  if (searchMode.value) {
    doSearch()
  } else {
    load()
  }
}

watch(
  currentPath,
  () => {
    clearSearch()
    load()
  },
  { immediate: true }
)

// ---------- 搜索 ----------
async function doSearch() {
  const q = keyword.value.trim()
  if (!q) {
    clearSearch()
    return
  }
  activeKeyword.value = q
  searchMode.value = true
  loading.value = true
  clearSelection()
  try {
    const res = await api.get('/fs/search', { params: { q, limit: 200 } })
    searchResults.value = res.data
  } catch (e) {
    searchResults.value = []
  } finally {
    loading.value = false
  }
}

function clearSearch() {
  searchMode.value = false
  searchResults.value = []
  activeKeyword.value = ''
  keyword.value = ''
}

function locationOf(path) {
  const idx = path.lastIndexOf('/')
  return idx <= 0 ? '/' : path.substring(0, idx)
}

// ---------- 选择与批量 ----------
function canSelect(row) {
  return currentPath.value !== '/' || searchMode.value
}

function onSelectionChange(selected) {
  selection.value = selected
}

function clearSelection() {
  tableRef.value?.clearSelection()
  selection.value = []
}

function onRowClick(row, column, event) {
  if (event?.target?.closest?.('.el-checkbox')) return
  openEntry(row)
}

// ---------- 打开/预览 ----------
function openEntry(row) {
  if (row.directory) {
    clearSearch()
    router.push({ path: '/files', query: { path: row.path } })
    return
  }
  if (['image', 'video', 'audio'].includes(row.kind)) {
    openViewer(row)
    return
  }
  const ext = extOf(row.name)
  if (ext === 'pdf') {
    pdfName.value = row.name
    pdfUrl.value = contentUrl(row.path)
    pdfVisible.value = true
    return
  }
  if (TEXT_EXTS.has(ext) || (row.mimeType || '').startsWith('text/')) {
    openText(row)
    return
  }
  window.open(contentUrl(row.path), '_blank')
}

function openViewer(row) {
  const items = mediaEntries.value
  viewerIndex.value = Math.max(0, items.findIndex((entry) => entry.path === row.path))
  viewerItems.value = items
  viewerVisible.value = true
}

function locateEntry(item) {
  viewerVisible.value = false
  const dir = locationOf(item.path)
  clearSearch()
  router.push({ path: '/files', query: { path: dir } })
}

async function openText(row) {
  textName.value = row.name
  textContent.value = ''
  textVisible.value = true
  textLoading.value = true
  try {
    const res = await fetch(contentUrl(row.path), {
      headers: { Range: 'bytes=0-262143' },
      credentials: 'same-origin'
    })
    if (!res.ok && res.status !== 206) throw new Error('HTTP ' + res.status)
    let text = await res.text()
    if (res.status === 206 || row.size > 262144) {
      text += '\n\n----- 内容较大，仅显示前 256 KB -----'
    }
    textContent.value = text
  } catch (e) {
    textContent.value = '读取失败：' + e.message
  } finally {
    textLoading.value = false
  }
}

function download(row) {
  window.open(downloadUrl(row.path), '_blank')
}

function extOf(name) {
  const idx = name.lastIndexOf('.')
  return idx >= 0 ? name.substring(idx + 1).toLowerCase() : ''
}

function iconOf(row) {
  if (row.directory) return 'Folder'
  const ext = extOf(row.name)
  if (row.kind === 'image') return 'Picture'
  if (row.kind === 'video') return 'VideoPlay'
  if (row.kind === 'audio') return 'Headset'
  if (ext === 'pdf') return 'Document'
  if (['zip', 'rar', '7z', 'tar', 'gz'].includes(ext)) return 'Box'
  if (TEXT_EXTS.has(ext)) return 'Memo'
  return 'Document'
}

function iconColor(row) {
  if (row.directory) return '#e6a23c'
  if (row.kind === 'image') return '#67c23a'
  if (row.kind === 'video') return '#2563eb'
  if (row.kind === 'audio') return '#9b59b6'
  if (extOf(row.name) === 'pdf') return '#f56c6c'
  return '#94a3b8'
}

// ---------- 分块上传 ----------
let taskUid = 0
const uploadTasks = ref([])
const queue = []
let pumping = false

const uploading = computed(() => uploadTasks.value.some((t) => t.status === 'uploading' || t.status === 'queued'))
const doneUploadCount = computed(() => uploadTasks.value.filter((t) => t.status === 'done').length)

function enqueueFiles(files) {
  if (!files.length) return
  const targetPath = currentPath.value
  for (const file of files) {
    const task = {
      uid: ++taskUid,
      name: file.name,
      size: file.size,
      percent: 0,
      status: 'queued',
      targetPath
    }
    uploadTasks.value.push(task)
    queue.push({ file, task })
  }
  pump()
}

async function pump() {
  if (pumping) return
  pumping = true
  let anyDone = false
  while (queue.length > 0) {
    const { file, task } = queue.shift()
    task.status = 'uploading'
    try {
      await chunkedUpload(file, task)
      task.percent = 100
      task.status = 'done'
      anyDone = true
    } catch (e) {
      task.status = 'error'
      task.error = e.response?.data?.message || e.message || '上传失败'
    }
  }
  pumping = false
  if (anyDone) {
    refreshAfterMutation()
  }
}

async function chunkedUpload(file, task) {
  const init = await api.post('/upload/init', {
    path: task.targetPath,
    name: file.name,
    size: file.size
  })
  const { uploadId, chunkSize, totalChunks, uploaded } = init.data
  const done = new Set(uploaded || [])
  let completed = done.size
  task.percent = Math.round((completed / totalChunks) * 100)
  for (let i = 0; i < totalChunks; i++) {
    if (done.has(i)) continue
    const start = i * chunkSize
    const end = Math.min(start + chunkSize, file.size)
    const blob = file.slice(start, end)
    await api.post('/upload/chunk', blob, {
      params: { uploadId, index: i },
      headers: { 'Content-Type': 'application/octet-stream' }
    })
    completed++
    task.percent = Math.round((completed / totalChunks) * 100)
  }
  await api.post('/upload/complete', null, { params: { uploadId } })
}

function taskStatusText(task) {
  if (task.status === 'queued') return '排队中'
  if (task.status === 'uploading') return `${task.percent}%`
  if (task.status === 'done') return '完成'
  return task.error || '失败'
}

function clearDoneTasks() {
  uploadTasks.value = uploadTasks.value.filter((t) => t.status === 'uploading' || t.status === 'queued')
}

function handleUploadRequest(option) {
  enqueueFiles([option.file])
  option.onSuccess?.()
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
  enqueueFiles(Array.from(event.dataTransfer.files || []))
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
    refreshAfterMutation()
  } catch (e) {
    // 已提示
  } finally {
    renameLoading.value = false
  }
}

// ---------- 移动 ----------
function openMove(row) {
  moveTargets.value = [row]
  moveExclude.value = row.directory ? row.path : locationOf(row.path)
  moveVisible.value = true
}

function openBatchMove() {
  moveTargets.value = [...selection.value]
  moveExclude.value = ''
  moveVisible.value = true
}

async function doMove(targetDir) {
  const targets = moveTargets.value
  let ok = 0
  let failed = 0
  for (const row of targets) {
    if (row.directory && (targetDir === row.path || targetDir.startsWith(row.path + '/'))) {
      ElMessage.warning(`不能把「${row.name}」移动到自身或其子目录`)
      failed++
      continue
    }
    try {
      await api.post('/fs/move', { path: row.path, targetDir })
      ok++
    } catch (e) {
      failed++
    }
  }
  if (ok > 0) ElMessage.success(`已移动 ${ok} 项${failed > 0 ? `，${failed} 项失败` : ''}`)
  moveVisible.value = false
  clearSelection()
  refreshAfterMutation()
}

// ---------- 删除 ----------
async function remove(row) {
  const extra = row.directory ? '及其中全部内容' : ''
  try {
    await ElMessageBox.confirm(
      `确定删除「${row.name}」${extra}？删除后无法恢复。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
    )
  } catch (e) {
    return
  }
  try {
    await api.delete('/fs', { params: { path: row.path } })
    ElMessage.success('已删除')
    refreshAfterMutation()
  } catch (e) {
    // 已提示
  }
}

async function batchDelete() {
  const targets = [...selection.value]
  if (targets.length === 0) return
  try {
    await ElMessageBox.confirm(
      `确定删除选中的 ${targets.length} 项？删除后无法恢复。`,
      '批量删除',
      { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
    )
  } catch (e) {
    return
  }
  let ok = 0
  for (const row of targets) {
    try {
      await api.delete('/fs', { params: { path: row.path } })
      ok++
    } catch (e) {
      // 单项失败不中断
    }
  }
  ElMessage.success(`已删除 ${ok} 项${ok < targets.length ? `，${targets.length - ok} 项失败` : ''}`)
  clearSelection()
  refreshAfterMutation()
}

function batchDownload() {
  if (selection.value.length === 0) return
  window.open(zipUrl(selection.value.map((row) => row.path)), '_blank')
}

function refreshAfterMutation() {
  if (searchMode.value) {
    doSearch()
  } else {
    load()
  }
}

// ---------- 分享 ----------
function openShare(row) {
  shareTarget.value = row
  shareLink.value = ''
  shareExpire.value = 0
  shareCode.value = ''
  shareVisible.value = true
}

async function doCreateShare() {
  creatingShare.value = true
  try {
    const res = await api.post('/shares', {
      path: shareTarget.value.path,
      expiresInHours: shareExpire.value || null,
      accessCode: shareCode.value.trim() || null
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

<style scoped>
.search-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 14px;
}

.file-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.file-search {
  width: 280px;
}

.mount-hint {
  color: #94a3b8;
  font-size: 12px;
}

.selection-hint {
  color: #2563eb;
  font-size: 13px;
}

.upload-panel {
  border: 1px solid #e4ecfc;
  border-radius: 10px;
  background: #fff;
  padding: 10px 14px;
  margin-bottom: 12px;
}

.upload-panel-head {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  color: #475569;
  margin-bottom: 6px;
}

.upload-panel-head a {
  color: #2563eb;
}

.upload-task {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 3px 0;
}

.task-name {
  width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}

.task-progress {
  flex: 1;
}

.task-status {
  width: 150px;
  text-align: right;
  font-size: 12px;
  color: #94a3b8;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-status.error {
  color: #f56c6c;
}

.load-more {
  text-align: center;
  padding: 18px 0 4px;
}

.pdf-frame {
  width: 100%;
  height: 76vh;
  border: none;
}

.text-preview {
  margin: 0;
  max-height: 70vh;
  overflow: auto;
  background: #f7f9fc;
  border-radius: 8px;
  padding: 14px 16px;
  font-family: 'Cascadia Code', Consolas, monospace;
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}

@media (max-width: 640px) {
  .file-search {
    width: 100%;
  }

  .upload-task {
    gap: 8px;
  }

  .task-name {
    width: 110px;
    flex: none;
  }

  .task-status {
    width: 88px;
    flex: none;
  }
}
</style>
