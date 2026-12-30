import type { RouteRecordRaw } from 'vue-router'
import type { AdminLevel, Perm } from '@/types/role'

export type CanFn = (perm: Perm) => boolean

/**
 * 侧栏菜单。meta.perm 缺省表示登录即可见；meta.requiresProject 表示需要先选择项目。
 * meta.icon 为 Iconify Remix 图标名（ri:*），由布局外壳渲染。
 */
export const menuRoutes: RouteRecordRaw[] = [
  { path: 'platform/tenants', name: 'platform-tenants', component: () => import('@/views/platform/tenants/index.vue'), meta: { title: '租户管理', icon: 'ri:building-2-line', admin: 'PLATFORM_ADMIN' } },
  { path: 'tenant/accounts', name: 'tenant-accounts', component: () => import('@/views/tenant/accounts/index.vue'), meta: { title: '账号管理', icon: 'ri:user-add-line', admin: 'TENANT_ADMIN' } },
  { path: '', name: 'dashboard', component: () => import('@/views/dashboard/index.vue'), meta: { title: '工作台', icon: 'ri:dashboard-line', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'discovery-tasks', name: 'discovery-tasks', component: () => import('@/views/discovery/tasks/index.vue'), meta: { title: '采集任务', icon: 'ri:radar-line', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'discovery-inventory', name: 'discovery-inventory', component: () => import('@/views/discovery/inventory/index.vue'), meta: { title: '资源清单', icon: 'ri:server-line', perm: 'VIEW', requiresProject: true } },
  { path: 'discovery-inventory/:id', name: 'discovery-inventory-detail', component: () => import('@/views/discovery/inventory/HostDetail.vue'), meta: { title: '资源详情', perm: 'VIEW', requiresProject: true, isHide: true } },
  { path: 'survey', name: 'survey', component: () => import('@/views/survey/index.vue'), meta: { title: '客户问卷', icon: 'ri:file-list-3-line', perm: 'SURVEY', requiresProject: true } },
  { path: 'assessment', name: 'assessment', component: () => import('@/views/assessment/index.vue'), meta: { title: '评估规划', icon: 'ri:bar-chart-box-line', perm: 'VIEW', requiresProject: true } },
  { path: 'migration', name: 'migration', component: () => import('@/views/migration/index.vue'), meta: { title: '数据迁移', icon: 'ri:folder-transfer-line', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'project', name: 'project', component: () => import('@/views/project/index.vue'), meta: { title: '项目设置', icon: 'ri:settings-3-line', requiresProject: true } },
  { path: 'projects', name: 'projects', component: () => import('@/views/projects/index.vue'), meta: { title: '项目列表', icon: 'ri:folder-3-line' } },
  { path: 'help', name: 'help', component: () => import('@/views/help/index.vue'), meta: { title: '使用说明', icon: 'ri:question-line' } }
]

/**
 * 按当前角色过滤菜单（PRD PJ-04）：无权限的菜单不显示。
 * meta.perm 缺省表示登录即可见（如项目列表、使用说明）；meta.isHide 的菜单始终隐藏；
 * meta.requiresProject 的菜单在未选择项目时隐藏；子菜单全部被过滤掉的父菜单不保留。
 */
export function visibleMenus(
  routes: RouteRecordRaw[],
  can: CanFn,
  options: { hasProject?: boolean; adminLevel?: AdminLevel | null } = {}
): RouteRecordRaw[] {
  const result: RouteRecordRaw[] = []
  for (const route of routes) {
    if (route.meta?.isHide) continue
    if (route.meta?.requiresProject && options.hasProject === false) continue
    const admin = route.meta?.admin as AdminLevel | undefined
    if (admin && options.adminLevel !== admin) continue
    const perm = route.meta?.perm as Perm | undefined
    if (perm && !can(perm)) continue
    if (route.children?.length) {
      const children = visibleMenus(route.children, can, options)
      if (!children.length) continue
      result.push({ ...route, children })
      continue
    }
    result.push(route)
  }
  return result
}
