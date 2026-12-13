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

      <!-- 提取码验证 -->
      <template v-else-if="info && needCode && !verified">
        <h2 class="share-title">{{ info.fileName }}</h2>
        <div class="share-meta">
          {{ info.directory ? '分享目录' : formatBytes(info.size) }} ·
          {{ info.expiresAt ? '有效期至 ' + formatDateTime(info.expiresAt) : '永久有效' }}
        </div>
        <div class="code-box">
          <el-input
            v-model="codeInput"
            placeholder="请输入提取码"
            maxlength="20"
            show-word-limit
            @keyup.enter="submitCode"
          >
            <template #prefix>
              <el-icon><Lock /></el-icon>
            </template>
          </el-input>
          <el-button type="primary" :loading="verifying" @click="submitCode">访问</el-button>
        </div>
        <p v-if="codeError" class="code-error">{{ codeError }}</p>
      </template>

      <template v-else-if="info">
        <!-- 单文件分享 -->
        <template v-if="!info.directory">
          <h2 class="share-title">{{ info.fileName }}</h2>
          <div class="share-meta">
            {{ formatBytes(info.size) }} ·
            {{ info.expiresAt ? '有效期至 ' + formatDateTime(info.expiresAt) : '永久有效' }}
          </div>
          <div v-if="info.kind === 'image'" class="share-file-preview">
            <img :src="fileViewUrl" alt="" />
          </div>
          <div v-else-if="info.kind === 'video'" class="share-file-preview">
            <video :src="fileContentUrl" controls></video>
          </div>
          <div v-else-if="info.kind === 'audio'" class="share-file-preview share-audio">
            <el-icon :size="52"><Headset /></el-icon>
            <audio :src="fileContentUrl" controls></audio>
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
          <div class="dir-actions">
            <el-breadcrumb separator="/" style="flex: 1; margin: 0">
              <el-breadcrumb-item>
                <a href="javascript:;" @click="loadEntries('')">根目录</a>
              </el-breadcrumb-item>
              <el-breadcrumb-item v-for="crumb in subCrumbs" :key="crumb.path">
                <a href="javascript:;" @click="loadEntries(crumb.path)">{{ crumb.label }}</a>
              </el-breadcrumb-item>
            </el-breadcrumb>
            <el-button size="small" type="primary" plain @click="downloadZip(subPath)">
              <el-icon><Download /></el-icon>
              打包下载
            </el-button>
          </div>
          <el-table :data="entries" v-loading="loading" size="small" empty-text="空目录">
            <el-table-column label="名称" min-width="260">
              <template #default="{ row }">
                <div class="file-name-cell" style="cursor: pointer" @click="openEntry(row)">
                  <span class="file-icon" :style="{ color: row.directory ? '#e6a23c' : '#2563eb' }">
                    <el-icon :size="20">
                      <Folder v-if="row.directory" />
                      <VideoPlay v-else-if="row.kind === 'video'" />
                      <Headset v-else-if="row.kind === 'audio'" />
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
            <el-table-column label="操作" width="130" align="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.directory"
                  text
                  type="primary"
                  size="small"
                  @click.stop="downloadZip(row.relativePath)"
                >
                  打包
                </el-button>
                <el-button
                  v-else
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
      v-if="info && info.directory && verified"
      :items="mediaEntries"
      :start-index="viewerIndex"
      :visible="viewerVisible"
      :public-token="token"
      :public-code="verifiedCode"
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

const codeInput = ref('')
const codeError = ref('')
const verifying = ref(false)
const verifiedCode = ref('')

const needCode = computed(() => !!info.value?.needsCode)
const verified = computed(() => !needCode.value || !!verifiedCode.value)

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

const mediaEntries = computed(() =>
  entries.value.filter(
    (entry) => !entry.directory && ['image', 'video', 'audio'].includes(entry.kind)
  )
)

function withCode(url) {
  if (!verifiedCode.value) return url
  return url + (url.includes('?') ? '&' : '?') + 'code=' + encodeURIComponent(verifiedCode.value)
}

const fileContentUrl = computed(() => withCode(`/api/public/shares/${token}/content`))
// 图片按真实格式返回（.png 里装着 HEIC 时浏览器解不开，后端会转成 JPEG）
const fileViewUrl = computed(() => withCode(`/api/public/shares/${token}/view`))

async function loadInfo() {
  try {
    const urlCode = route.query.code ? String(route.query.code) : ''
    const params = urlCode ? { code: urlCode } : {}
    const res = await api.get(`/public/shares/${token}`, { params })
    info.value = res.data
    if (res.data.needsCode && urlCode) {
      verifiedCode.value = urlCode
    }
    if (res.data.directory && verified.value) {
      await loadEntries('')
    }
  } catch (e) {
    if (e.response?.status === 401) {
      codeError.value = '提取码错误'
      // 重新拉取不带 code 的信息，展示提取码输入框
      try {
        const res = await api.get(`/public/shares/${token}`)
        info.value = res.data
      } catch (ignored) {
        error.value = e.response?.data?.message || '分享不存在或已失效'
      }
    } else {
      error.value = e.response?.data?.message || '分享不存在或已失效'
    }
  }
}

async function submitCode() {
  const code = codeInput.value.trim()
  if (!code) {
    codeError.value = '请输入提取码'
    return
  }
  verifying.value = true
  codeError.value = ''
  try {
    const res = await api.get(`/public/shares/${token}`, { params: { code } })
    info.value = res.data
    verifiedCode.value = code
    if (res.data.directory) {
      await loadEntries('')
    }
  } catch (e) {
    codeError.value =
      e.response?.status === 401 ? '提取码错误，请重试' : e.response?.data?.message || '验证失败'
  } finally {
    verifying.value = false
  }
}

async function loadEntries(path) {
  loading.value = true
  try {
    const res = await api.get(`/public/shares/${token}/list`, {
      params: { path, code: verifiedCode.value || undefined }
    })
    entries.value = res.data
    subPath.value = path || ''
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
  if (['image', 'video', 'audio'].includes(row.kind)) {
    viewerIndex.value = Math.max(
      0,
      mediaEntries.value.findIndex((entry) => entry.relativePath === row.relativePath)
    )
    viewerVisible.value = true
    return
  }
  downloadFile(row.relativePath)
}

function downloadFile(relativePath) {
  const params = []
  if (relativePath) params.push('path=' + encodeURIComponent(relativePath))
  if (verifiedCode.value) params.push('code=' + encodeURIComponent(verifiedCode.value))
  const query = params.length ? '?' + params.join('&') : ''
  window.location.href = `/api/public/shares/${token}/download${query}`
}

function downloadZip(relativePath) {
  const params = []
  if (relativePath) params.push('path=' + encodeURIComponent(relativePath))
  if (verifiedCode.value) params.push('code=' + encodeURIComponent(verifiedCode.value))
  const query = params.length ? '?' + params.join('&') : ''
  window.location.href = `/api/public/shares/${token}/zip${query}`
}

onMounted(loadInfo)
</script>

<style scoped>
.code-box {
  display: flex;
  gap: 10px;
  margin-top: 18px;
}

.code-error {
  color: #f56c6c;
  font-size: 12.5px;
  margin: 10px 0 0;
}

.dir-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 16px 0 10px;
}

.share-audio {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 14px;
  padding: 24px 0;
  background: #f7f9fc;
  border-radius: 10px;
}

.share-audio audio {
  width: min(420px, 80%);
}
</style>
