import { createRouter, createWebHistory } from 'vue-router'
import { AUTH_FLAG_KEY } from '../api'

const routes = [
  { path: '/login', component: () => import('../views/LoginView.vue'), meta: { public: true } },
  { path: '/', redirect: '/files' },
  { path: '/files', component: () => import('../views/FilesView.vue') },
  { path: '/album', component: () => import('../views/AlbumView.vue') },
  { path: '/mounts', component: () => import('../views/MountsView.vue') },
  { path: '/shares', component: () => import('../views/SharesView.vue') },
  { path: '/recycle', component: () => import('../views/RecycleView.vue') },
  { path: '/s/:token', component: () => import('../views/ShareAccessView.vue'), meta: { public: true } },
  { path: '/:pathMatch(.*)*', redirect: '/files' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach((to) => {
  if (to.meta.public) return true
  if (localStorage.getItem(AUTH_FLAG_KEY) !== '1') {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  return true
})

export default router
