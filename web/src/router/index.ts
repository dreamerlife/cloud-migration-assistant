import {
  createRouter,
  createWebHistory,
  type RouteLocationNormalized,
  type RouteRecordRaw,
  type Router,
  type RouterHistory
} from 'vue-router'
import AppLayout from '@/layouts/AppLayout.vue'
import { useSession } from '@/stores/session'
import { bootstrapSession } from '@/stores/bootstrap'
import { menuRoutes } from './menu'
import { landingPath } from './landing'
import type { AdminLevel, Perm } from '@/types/role'

export { menuRoutes }

export const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: () => import('@/views/login/index.vue'), meta: { title: '登录', public: true, isFullPage: true } },
  { path: '/invitations/:token', name: 'invite', component: () => import('@/views/invite/index.vue'), meta: { title: '设置密码', public: true, isFullPage: true } },
  { path: '/', component: AppLayout, children: menuRoutes },
  { path: '/s/:token', name: 'survey-public', component: () => import('@/views/survey/index.vue'), meta: { title: '应用问卷', public: true, isFullPage: true } }
]

export interface GuardSession {
  readonly isAuthenticated: boolean
  readonly projectId: string
  readonly adminLevel?: AdminLevel | null
  can(perm: Perm): boolean
}

type GuardTarget = Pick<RouteLocationNormalized, 'meta' | 'fullPath' | 'name' | 'query'>

function safeRedirect(query: GuardTarget['query'], adminLevel?: AdminLevel | null): string {
  const redirect = query?.redirect
  if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//') && !redirect.startsWith('/login')) {
    return redirect
  }
  return landingPath(adminLevel)
}

/**
 * 未登录跳 /login；已登录访问登录页回到来源页；
 * 无权限菜单不可访问（PRD PJ-04）；需要项目上下文的页面在未选择项目时跳项目列表。
 */
export function authGuard(to: GuardTarget, session: GuardSession) {
  if (to.meta.public) {
    if (to.name === 'login' && session.isAuthenticated) {
      return { path: safeRedirect(to.query, session.adminLevel) }
    }
    return true
  }
  if (!session.isAuthenticated) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.meta.requiresProject && !session.projectId) return { name: 'projects' }
  const perm = to.meta.perm as Perm | undefined
  if (perm && !session.can(perm)) return { name: 'help' }
  const admin = to.meta.admin as AdminLevel | undefined
  if (admin && session.adminLevel !== admin) return { name: 'help' }
  return true
}

export function createAppRouter(
  history: RouterHistory = createWebHistory(),
  beforeGuard?: () => Promise<void>
): Router {
  const router = createRouter({ history, routes })
  router.beforeEach(async (to) => {
    // 首次进入时先恢复会话与项目角色，菜单与路由权限据此判断
    if (beforeGuard) await beforeGuard()
    return authGuard(to, useSession())
  })
  return router
}

export const router = createAppRouter(createWebHistory(), bootstrapSession)
