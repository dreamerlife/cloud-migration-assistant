import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import Layout from '@/layouts/LayoutShell.vue'
import { useSession } from '@/stores/session'
import type { Perm } from '@/types/role'

export const menuRoutes: RouteRecordRaw[] = [
      { path: '', name: 'dashboard', component: () => import('@/views/dashboard/index.vue'), meta: { title: '工作台', icon: 'Odometer', perm: 'WORKBENCH' } },
      { path: 'discovery-tasks', name: 'discovery-tasks', component: () => import('@/views/discovery/tasks/index.vue'), meta: { title: '采集任务', icon: 'Aim', perm: 'WORKBENCH' } },
      { path: 'discovery-inventory', name: 'discovery-inventory', component: () => import('@/views/discovery/inventory/index.vue'), meta: { title: '资源清单', icon: 'Monitor', perm: 'VIEW' } },
      { path: 'survey', name: 'survey', component: () => import('@/views/survey/index.vue'), meta: { title: '客户问卷', icon: 'Document', perm: 'SURVEY' } },
      { path: 'assessment', name: 'assessment', component: () => import('@/views/assessment/index.vue'), meta: { title: '评估规划', icon: 'DataAnalysis', perm: 'VIEW' } },
      { path: 'migration', name: 'migration', component: () => import('@/views/migration/index.vue'), meta: { title: '数据迁移', icon: 'FolderOpened', perm: 'WORKBENCH' } },
      { path: 'project', name: 'project', component: () => import('@/views/project/index.vue'), meta: { title: '项目设置', icon: 'User', perm: 'SURVEY' } },
      { path: 'help', name: 'help', component: () => import('@/views/help/index.vue'), meta: { title: '使用说明', icon: 'QuestionFilled', perm: 'SURVEY' } }
]

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', component: Layout, props: { menuList: menuRoutes, systemName: '云迁移助手' }, children: menuRoutes },
    { path: '/s/:token', name: 'survey-public', component: () => import('@/views/survey/index.vue'), meta: { title: '应用问卷', isFullPage: true } }
  ]
})

// 无权限的菜单不可访问（PRD PJ-04）
router.beforeEach((to) => {
  const perm = to.meta.perm as Perm | undefined
  if (perm && !useSession().can(perm)) return { name: 'help' }
})
