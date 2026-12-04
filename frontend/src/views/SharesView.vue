<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <div>
          <h2 class="page-title">分享管理</h2>
          <p class="page-desc">在文件列表中点击「分享」即可创建链接，这里管理已创建的分享</p>
        </div>
        <div class="page-actions">
          <el-button :loading="loading" @click="load">
            <el-icon><Refresh /></el-icon>
            刷新
          </el-button>
        </div>
      </div>

      <el-table :data="shares" v-loading="loading" empty-text="还没有创建分享">
        <el-table-column label="名称" min-width="220">
          <template #default="{ row }">
            <div class="file-name-cell">
              <span class="file-icon" :style="{ color: row.directory ? '#e6a23c' : '#409eff' }">
                <el-icon :size="22">
                  <Folder v-if="row.directory" />
                  <Document v-else />
                </el-icon>
              </span>
              <span class="name-text">{{ row.fileName }}</span>
              <el-tag v-if="row.directory" size="small" type="info" effect="plain">目录</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="虚拟路径" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ row.virtualPath }}</span>
          </template>
        </el-table-column>
        <el-table-column label="过期时间" width="170">
          <template #default="{ row }">
            <span v-if="!row.expiresAt" class="muted">永久有效</span>
            <span v-else-if="isExpired(row)" style="color: #f56c6c">
              {{ formatDateTime(row.expiresAt) }}（已过期）
            </span>
            <span v-else class="muted">{{ formatDateTime(row.expiresAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="下载次数" width="100" align="center" prop="downloadCount" />
        <el-table-column label="操作" width="190" align="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="copyLink(row)">复制链接</el-button>
            <el-button text size="small" @click="openLink(row)">打开</el-button>
            <el-button text type="danger" size="small" @click="remove(row)">取消分享</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </AppLayout>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppLayout from '../layout/AppLayout.vue'
import api, { copyText, formatDateTime } from '../api'

const shares = ref([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const res = await api.get('/shares')
    shares.value = res.data
  } catch (e) {
    // 已提示
  } finally {
    loading.value = false
  }
}

onMounted(load)

function linkOf(row) {
  return `${window.location.origin}/s/${row.token}`
}

function isExpired(row) {
  return row.expiresAt && new Date(row.expiresAt) < new Date()
}

async function copyLink(row) {
  const ok = await copyText(linkOf(row))
  if (ok) {
    ElMessage.success('链接已复制')
  } else {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function openLink(row) {
  window.open(linkOf(row), '_blank')
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`确定取消「${row.fileName}」的分享吗？链接将立即失效。`, '取消分享', {
      type: 'warning',
      confirmButtonText: '取消分享'
    })
  } catch (e) {
    return
  }
  try {
    await api.delete(`/shares/${row.id}`)
    ElMessage.success('已取消')
    load()
  } catch (e) {
    // 已提示
  }
}
</script>
