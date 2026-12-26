import { createRouter, createWebHashHistory, createWebHistory } from 'vue-router'
import LoginView from '@/views/LoginView.vue'
import { getToken } from '@/utils/authToken'

const useHashHistory = import.meta.env.VITE_USE_MOCK === 'true'
const staticDemo = import.meta.env.VITE_USE_MOCK === 'true'

const router = createRouter({
  history: useHashHistory ? createWebHashHistory() : createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: LoginView,
    },
    {
      path: '/',
      name: 'interview-list',
      component: () => import('@/views/InterviewListView.vue'),
    },
    {
      path: '/interviews/:id',
      name: 'interview-detail',
      component: () => import('@/views/InterviewDetailView.vue'),
      props: (route) => ({ id: Number(route.params.id) }),
    },
  ],
})

router.beforeEach((to) => {
  if (staticDemo) return true
  if (to.path === '/login') {
    return getToken() ? '/' : true
  }
  return getToken() ? true : { path: '/login' }
})

export default router
