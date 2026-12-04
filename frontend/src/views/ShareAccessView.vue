<template>
  <div class="share-page">
    <div class="share-card">
      <div class="share-brand">
        <span class="logo-dot"></span>
        WebPan 分享
      </div>

      <el-result
        v-if="error"
        icon="error"
        :title="error"
        sub-title="链接可能已被取消或已过期"
      />

      <template v-else-if="info">
        <!-- 单文件分享 -->
        <template v-if="!info.directory">
          <h2 class="share-title">{{ info.fileName }}</h2>
          <div class="share-meta">
            {{ formatBytes(info.size) }} ·
            {{ info.expiresAt ? '有效期至 ' + formatDateTime(info.expiresAt) : '永久有效' }}
          </div>
          <div v-if="info.kind === 'image'" class="share-file-preview">
            <img :src="fileContentUrl" alt="" />
          </div>
          <div v-else-if="info.kind === 'video'" class="share-file-preview">
            <video :src="fileContentUrl" controls></video>
          </div>
          <div v-else class="share-nofile">
            <el-icon :size="52"><Document /></el-icon>
            <p>该文件类型不支持在线预览，请下载后查看</p>
          </div>
          <div class="share-actions">
            <el-button type="primary" size="large" @click="downloadFile()">
              <el-icon><Download /></el-icon>
              &nbsp;下载文件
            </el-button>
          </div>
        </template>

        <!-- 目录分享 -->
        <template v-else>
          <h2 class="share-title">{{ info.fileName }}</h2>
          <div class="share-meta">
            分享目录 ·
            {{ info.expiresAt ? '有效期至 ' + formatDateTime(info.expiresAt) : '永久有效' }}
          </div>
          <el-breadcrumb separator="/" style="margin: 16px 0">
            <el-breadcrumb-item>
              <a href="javascript:;" @click="loadEntries('')">根目录</a>
            </el-breadcrumb-item>
            <el-breadcrumb-item v-for="crumb in subCrumbs" :key="crumb.path">
              <a href="javascript:;" @click="loadEntries(crumb.path)">{{ crumb.label }}</a>
            </el-breadcrumb-item>
          </el-breadcrumb>
          <el-table :data="entries" v-loading="loading" size="small" empty-text="空目录">
            <el-table-column label="名称" min-width="260">
              <template #default="{ row }">
                <div class="file-name-cell" style="cursor: pointer" @click="openEntry(row)">
                  <span class="file-icon" :style="{ color: row.directory ? '#e6a23c' : '#409eff' }">
                    <el-icon :size="20">
                      <Folder v-if="row.directory" />
                      <VideoPlay v-else-if="row.kind === 'video'" />
                      <Picture v-else-if="row.kind === 'image'" />
                      <Document v-else />
                    </el-icon>
                  </span>
                  <span class="name-text">{{ row.name }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="大小" width="100" align="right">
              <template #default="{ row }">
                {{ row.directory ? '-' : formatBytes(row.size) }}
              </template>
            </el-table-column>
            <el-table-column label="操作" width="110" align="right">
              <template #default="{ row }">
                <el-button
                  v-if="!row.directory"
                  text
                  type="primary"
                  size="small"
                  @click.stop="downloadFile(row.relativePath)"
                >
                  下载
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </template>
    </div>

    <MediaViewer
      v-if="info && info.directory"
      :items="mediaEntries"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      :public-token="token"
      @close="viewerVisible = false"
    />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import MediaViewer from '../components/MediaViewer.vue'
import api, { formatBytes, formatDateTime } from '../api'

const route = useRoute()
const token = route.params.token

const info = ref(null)
const error = ref('')
const entries = ref([])
const subPath = ref('')
const loading = ref(false)
const viewerVisible = ref(false)
const viewerIndex = ref(0)

const fileContentUrl = computed(() => `/api/public/shares/${token}/content`)

const subCrumbs = computed(() => {
  if (!subPath.value) return []
  const parts = subPath.value.split('/').filter(Boolean)
  const result = []
  let acc = ''
  for (const part of parts) {
    acc = acc ? `${acc}/${part}` : part
    result.push({ label: part, path: acc })
  }
  return result
})

const mediaEntries = computed(() => entries.value.filter((entry) => !entry.directory && entry.kind))

async function loadInfo() {
  try {
    const res = await api.get(`/public/shares/${token}`)
    info.value = res.data
    if (res.data.directory) {
      await loadEntries('')
    }
  } catch (e) {
    error.value = e.response?.data?.message || '分享不存在或已失效'
  }
}

async function loadEntries(path) {
  loading.value = true
  try {
    const res = await api.get(`/public/shares/${token}/list`, { params: { path } })
    entries.value = res.data
    subPath.value = path
  } catch (e) {
    entries.value = []
  } finally {
    loading.value = false
  }
}

function openEntry(row) {
  if (row.directory) {
    loadEntries(row.relativePath)
    return
  }
  if (row.kind === 'image' || row.kind === 'video') {
    viewerIndex.value = mediaEntries.value.findIndex(
      (entry) => entry.relativePath === row.relativePath
    )
    viewerVisible.value = true
    return
  }
  downloadFile(row.relativePath)
}

function downloadFile(relativePath) {
  const query = relativePath ? `?path=${encodeURIComponent(relativePath)}` : ''
  window.location.href = `/api/public/shares/${token}/download${query}`
}

onMounted(loadInfo)
</script>
