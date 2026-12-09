<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <div>
          <h2 class="page-title">回收站</h2>
          <p class="page-desc">删除的文件会在这里保留 30 天，到期自动清理；可随时还原或彻底删除</p>
        </div>
        <div class="page-actions">
          <el-button :loading="loading" @click="load">
            <el-icon><Refresh /></el-icon>
            刷新
          </el-button>
          <el-button
            type="danger"
            plain
            :disabled="items.length === 0"
            @click="purgeAll"
          >
            <el-icon><Delete /></el-icon>
            清空回收站
          </el-button>
        </div>
      </div>

      <el-table class="wp-table" :data="items" v-loading="loading" empty-text="回收站是空的">
        <el-table-column label="名称" min-width="220">
          <template #default="{ row }">
            <div class="file-name-cell">
              <span class="file-icon" :style="{ color: row.directory ? '#e6a23c' : '#94a3b8' }">
                <el-icon :size="22">
                  <Folder v-if="row.directory" />
                  <Document v-else />
                </el-icon>
              </span>
              <span class="name-text">{{ row.name }}</span>
              <el-tag v-if="row.directory" size="small" type="info" effect="plain">目录</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="原位置" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ row.originalPath }}</span>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="100" align="right">
          <template #default="{ row }">
            {{ row.directory ? '-' : formatBytes(row.size) }}
          </template>
        </el-table-column>
        <el-table-column label="删除时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.deletedAt) }}</template>
        </el-table-column>
        <el-table-column label="保留至" width="170">
          <template #default="{ row }">
            <span class="muted">{{ formatDateTime(row.expireAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" align="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="restore(row)">还原</el-button>
            <el-button text type="danger" size="small" @click="purge(row)">彻底删除</el-button>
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
import api, { formatBytes, formatDateTime } from '../api'

const items = ref([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const res = await api.get('/recycle')
    items.value = res.data
  } catch (e) {
    // 已提示
  } finally {
    loading.value = false
  }
}

onMounted(load)

async function restore(row) {
  try {
    await api.post(`/recycle/${row.id}/restore`)
    ElMessage.success('已还原到原位置')
    load()
  } catch (e) {
    // 已提示
  }
}

async function purge(row) {
  try {
    await ElMessageBox.confirm(
      `彻底删除「${row.name}」后无法恢复，确定吗？`,
      '彻底删除',
      { type: 'warning', confirmButtonText: '彻底删除', confirmButtonClass: 'el-button--danger' }
    )
  } catch (e) {
    return
  }
  try {
    await api.delete(`/recycle/${row.id}`)
    ElMessage.success('已彻底删除')
    load()
  } catch (e) {
    // 已提示
  }
}

async function purgeAll() {
  try {
    await ElMessageBox.confirm('清空回收站会彻底删除其中的全部内容，无法恢复，确定吗？', '清空回收站', {
      type: 'warning',
      confirmButtonText: '清空',
      confirmButtonClass: 'el-button--danger'
    })
  } catch (e) {
    return
  }
  try {
    await api.delete('/recycle')
    ElMessage.success('回收站已清空')
    load()
  } catch (e) {
    // 已提示
  }
}
</script>
