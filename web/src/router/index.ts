import {
  createRouter,
  createWebHistory,
  type RouteLocationNormalized,
  type RouteRecordRaw,
  type Router,
  type RouterHistory
} from 'vue-router'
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

export const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: () => import('@/views/login/index.vue'), meta: { title: '登录', public: true, isFullPage: true } },
  { path: '/', component: Layout, props: { menuList: menuRoutes, systemName: '云迁移助手' }, children: menuRoutes },
  { path: '/s/:token', name: 'survey-public', component: () => import('@/views/survey/index.vue'), meta: { title: '应用问卷', public: true, isFullPage: true } }
]

export interface GuardSession {
  readonly isAuthenticated: boolean
  can(perm: Perm): boolean
}

type GuardTarget = Pick<RouteLocationNormalized, 'meta' | 'fullPath' | 'name' | 'query'>

function safeRedirect(query: GuardTarget['query']): string {
  const redirect = query?.redirect
  if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//') && !redirect.startsWith('/login')) {
    return redirect
  }
  return '/'
}

/** 未登录跳 /login；已登录访问登录页回到来源页；无权限菜单不可访问（PRD PJ-04） */
export function authGuard(to: GuardTarget, session: GuardSession) {
  if (to.meta.public) {
    if (to.name === 'login' && session.isAuthenticated) {
      return { path: safeRedirect(to.query) }
    }
    return true
  }
  if (!session.isAuthenticated) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  const perm = to.meta.perm as Perm | undefined
  if (perm && !session.can(perm)) return { name: 'help' }
  return true
}

export function createAppRouter(history: RouterHistory = createWebHistory()): Router {
  const router = createRouter({ history, routes })
  router.beforeEach((to) => authGuard(to, useSession()))
  return router
}

export const router = createAppRouter()
