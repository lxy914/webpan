import axios from 'axios'
import { ElMessage } from 'element-plus'
import router from '../router'

export const AUTH_FLAG_KEY = 'webpan_authed'

const api = axios.create({ baseURL: '/api', timeout: 0 })

api.interceptors.response.use(
  (res) => res,
  (error) => {
    const status = error.response?.status
    const message = error.response?.data?.message
    if (status === 401) {
      const current = router.currentRoute.value
      // 公开页面（分享提取码校验失败等）的 401 交由页面自行处理，不影响登录态
      if (current.meta.public) {
        return Promise.reject(error)
      }
      localStorage.removeItem(AUTH_FLAG_KEY)
      if (current.path !== '/login') {
        router.push({ path: '/login', query: { redirect: current.fullPath } })
      }
    } else if (message) {
      ElMessage.error(message)
    } else if (error.code === 'ERR_NETWORK') {
      ElMessage.error('网络错误，请检查服务是否运行')
    }
    return Promise.reject(error)
  }
)

export default api

export function thumbnailUrl(path, w = 400) {
  return `/api/fs/thumbnail?path=${encodeURIComponent(path)}&w=${w}`
}

export function contentUrl(path) {
  return `/api/fs/content?path=${encodeURIComponent(path)}`
}

// 图片查看专用：后端按文件真实格式决定原样返回还是转成 JPEG（HEIC/TIFF 浏览器解不了）
export function viewUrl(path) {
  return `/api/fs/view?path=${encodeURIComponent(path)}`
}

export function downloadUrl(path) {
  return `/api/fs/download?path=${encodeURIComponent(path)}`
}

/** 打包下载：paths 可以是单个路径或路径数组 */
export function zipUrl(paths) {
  const joined = Array.isArray(paths) ? paths.join(',') : paths
  return `/api/fs/zip?paths=${encodeURIComponent(joined)}`
}

export function formatBytes(bytes) {
  if (bytes === null || bytes === undefined) return '-'
  if (bytes === 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let i = 0
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024
    i++
  }
  return `${value >= 100 ? Math.round(value) : value.toFixed(1)} ${units[i]}`
}

export function formatDuration(ms) {
  if (!ms || ms <= 0) return ''
  const total = Math.round(ms / 1000)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const two = (n) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${two(m)}:${two(s)}` : `${m}:${two(s)}`
}

export function formatDateTime(value) {
  if (!value) return '-'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return value
  const two = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}`
}

/** 复制文本，兼容 http 环境（非安全上下文没有 clipboard API） */
export async function copyText(text) {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch (e) {
    // 走降级方案
  }
  const textarea = document.createElement('textarea')
  textarea.value = text
  textarea.style.position = 'fixed'
  textarea.style.opacity = '0'
  document.body.appendChild(textarea)
  textarea.select()
  try {
    return document.execCommand('copy')
  } catch (e) {
    return false
  } finally {
    document.body.removeChild(textarea)
  }
}
