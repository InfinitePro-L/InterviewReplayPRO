import { createRouter, createWebHashHistory, createWebHistory } from 'vue-router'

const useHashHistory = import.meta.env.VITE_USE_MOCK === 'true'

const router = createRouter({
  history: useHashHistory ? createWebHashHistory() : createWebHistory(),
  routes: [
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

export default router
