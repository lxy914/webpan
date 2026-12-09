<template>
  <AppLayout>
    <div class="page">
      <div class="page-header">
        <div>
          <h2 class="page-title">挂载管理</h2>
          <p class="page-desc">把服务器上的任意目录映射为网盘中的虚拟目录，类似 Alist 的挂载</p>
        </div>
        <div class="page-actions">
          <el-button :loading="loading" @click="load(true)">
            <el-icon><Refresh /></el-icon>
            刷新
          </el-button>
          <el-button type="primary" @click="openCreate">
            <el-icon><Plus /></el-icon>
            添加挂载
          </el-button>
        </div>
      </div>

      <el-table
        class="wp-table"
        :data="mounts"
        v-loading="loading"
        empty-text="还没有挂载，点击右上角「添加挂载」开始"
      >
        <el-table-column label="名称" min-width="130" prop="name" />
        <el-table-column label="虚拟路径" width="150">
          <template #default="{ row }">
            <el-tag effect="plain">{{ row.virtualPath }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="物理路径" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ row.physicalPath }}</span>
          </template>
        </el-table-column>
        <el-table-column label="相册" width="80" align="center">
          <template #default="{ row }">
            <el-tag :type="row.albumEnabled ? 'success' : 'info'" size="small">
              {{ row.albumEnabled ? '开启' : '关闭' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="媒体数" width="90" align="right">
          <template #default="{ row }">{{ row.mediaCount }}</template>
        </el-table-column>
        <el-table-column label="扫描状态" width="190">
          <template #default="{ row }">
            <template v-if="row.scan && row.scan.phase === 'scanning'">
              <el-progress :percentage="scanPercent(row)" :stroke-width="6" />
              <div class="scan-sub" v-if="row.scan.dirsSkipped">
                跳过 {{ row.scan.dirsSkipped }} 个未变更目录
              </div>
            </template>
            <el-tag v-else-if="row.scan && row.scan.phase === 'starting'" size="small">
              准备扫描…
            </el-tag>
            <el-tag v-else-if="row.scan && row.scan.phase === 'failed'" type="danger" size="small">
              扫描失败
            </el-tag>
            <span v-else-if="row.lastScanAt" class="muted">
              {{ formatDateTime(row.lastScanAt) }}
            </span>
            <span v-else class="muted light">未扫描</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="260" align="right">
          <template #default="{ row }">
            <el-button
              text
              type="primary"
              size="small"
              :disabled="!row.albumEnabled || isScanning(row)"
              @click="scan(row, false)"
            >
              增量扫描
            </el-button>
            <el-button
              text
              size="small"
              :disabled="!row.albumEnabled || isScanning(row)"
              @click="scan(row, true)"
            >
              全量重扫
            </el-button>
            <el-button text size="small" @click="openEdit(row)">编辑</el-button>
            <el-button text type="danger" size="small" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑挂载' : '添加挂载'"
      width="540px"
    >
      <el-form label-width="90px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="例如：家庭照片" />
        </el-form-item>
        <el-form-item label="物理路径" required>
          <el-input
            v-model="form.physicalPath"
            placeholder="服务器上的目录绝对路径，例如 D:\Photos 或 /mnt/data/photos"
          />
        </el-form-item>
        <el-form-item label="虚拟路径" required>
          <el-input v-model="form.virtualPath" placeholder="对外路径，例如 /photos">
            <template #prepend>/</template>
          </el-input>
        </el-form-item>
        <el-form-item label="相册扫描">
          <el-switch v-model="form.albumEnabled" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="form.sortOrder" :min="0" />
        </el-form-item>
      </el-form>
      <div class="dialog-tip">
        虚拟路径不能与其他挂载相同或嵌套；物理路径必须是服务器上已存在的目录。修改路径会清空并重新扫描相册。
      </div>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </AppLayout>
</template>

<script setup>
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppLayout from '../layout/AppLayout.vue'
import api, { formatDateTime } from '../api'

const mounts = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const editingId = ref(null)
const saving = ref(false)
const form = reactive({
  name: '',
  physicalPath: '',
  virtualPath: '',
  albumEnabled: true,
  sortOrder: 0
})

let timer = null
let pollDelay = 0

const SCAN_POLL_MS = 2000
const IDLE_POLL_MS = 60000

async function load(showLoading = false) {
  if (showLoading) loading.value = true
  try {
    const res = await api.get('/mounts')
    mounts.value = res.data
  } catch (e) {
    // 已提示
  } finally {
    if (showLoading) loading.value = false
  }
  schedulePolls()
}

// 有挂载在扫描时密集刷新进度，空闲时降到一分钟一次；页面不可见时不请求
function schedulePolls() {
  const want = mounts.value.some(isScanning) ? SCAN_POLL_MS : IDLE_POLL_MS
  if (timer && want === pollDelay) return
  if (timer) clearInterval(timer)
  pollDelay = want
  timer = setInterval(() => {
    if (!document.hidden) load(false)
  }, want)
}

function onVisibilityChange() {
  if (!document.hidden) load(false)
}

onMounted(() => {
  load(true)
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})

function isScanning(row) {
  return row.scan && ['starting', 'scanning'].includes(row.scan.phase)
}

function scanPercent(row) {
  if (!row.scan || !row.scan.total) return 0
  return Math.round((row.scan.processed / row.scan.total) * 100)
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    name: '',
    physicalPath: '',
    virtualPath: '',
    albumEnabled: true,
    sortOrder: mounts.value.length
  })
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, {
    name: row.name,
    physicalPath: row.physicalPath,
    virtualPath: row.virtualPath,
    albumEnabled: row.albumEnabled,
    sortOrder: row.sortOrder
  })
  dialogVisible.value = true
}

function normalizeVirtual(value) {
  let v = (value || '').trim()
  if (!v) return ''
  if (!v.startsWith('/')) v = '/' + v
  return v
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请输入名称')
    return
  }
  if (!form.physicalPath.trim()) {
    ElMessage.warning('请输入物理路径')
    return
  }
  const virtualPath = normalizeVirtual(form.virtualPath)
  if (!virtualPath || virtualPath === '/') {
    ElMessage.warning('请输入虚拟路径')
    return
  }
  saving.value = true
  const payload = {
    name: form.name.trim(),
    physicalPath: form.physicalPath.trim(),
    virtualPath,
    albumEnabled: form.albumEnabled,
    sortOrder: form.sortOrder
  }
  try {
    if (editingId.value) {
      await api.put(`/mounts/${editingId.value}`, payload)
      ElMessage.success('已保存')
    } else {
      await api.post('/mounts', payload)
      ElMessage.success('挂载已添加，正在扫描相册')
    }
    dialogVisible.value = false
    load(true)
  } catch (e) {
    // 已提示
  } finally {
    saving.value = false
  }
}

async function scan(row, full) {
  try {
    await api.post(`/mounts/${row.id}/scan?full=${full ? 'true' : 'false'}`)
    ElMessage.success(full ? '已开始全量重扫' : '已开始增量扫描')
    load(false)
  } catch (e) {
    // 已提示
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除挂载「${row.name}」吗？只会移除映射，不会删除服务器上的文件。`,
      '删除挂载',
      { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
    )
  } catch (e) {
    return
  }
  try {
    await api.delete(`/mounts/${row.id}`)
    ElMessage.success('已删除')
    load(true)
  } catch (e) {
    // 已提示
  }
}
</script>

<style scoped>
.scan-sub {
  font-size: 11px;
  color: var(--el-text-color-secondary);
  line-height: 1.4;
  margin-top: 2px;
}
</style>
