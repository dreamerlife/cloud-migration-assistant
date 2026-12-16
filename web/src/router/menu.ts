import type { RouteRecordRaw } from 'vue-router'
import type { Perm } from '@/types/role'

export type CanFn = (perm: Perm) => boolean

/**
 * 侧栏菜单。meta.perm 缺省表示登录即可见；meta.requiresProject 表示需要先选择项目。
 * 图标名与 @element-plus/icons-vue 的组件名一致，由布局外壳渲染。
 */
export const menuRoutes: RouteRecordRaw[] = [
  { path: '', name: 'dashboard', component: () => import('@/views/dashboard/index.vue'), meta: { title: '工作台', icon: 'Odometer', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'discovery-tasks', name: 'discovery-tasks', component: () => import('@/views/discovery/tasks/index.vue'), meta: { title: '采集任务', icon: 'Aim', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'discovery-inventory', name: 'discovery-inventory', component: () => import('@/views/discovery/inventory/index.vue'), meta: { title: '资源清单', icon: 'Monitor', perm: 'VIEW', requiresProject: true } },
  { path: 'survey', name: 'survey', component: () => import('@/views/survey/index.vue'), meta: { title: '客户问卷', icon: 'Document', perm: 'SURVEY', requiresProject: true } },
  { path: 'assessment', name: 'assessment', component: () => import('@/views/assessment/index.vue'), meta: { title: '评估规划', icon: 'DataAnalysis', perm: 'VIEW', requiresProject: true } },
  { path: 'migration', name: 'migration', component: () => import('@/views/migration/index.vue'), meta: { title: '数据迁移', icon: 'FolderOpened', perm: 'WORKBENCH', requiresProject: true } },
  { path: 'project', name: 'project', component: () => import('@/views/project/index.vue'), meta: { title: '项目设置', icon: 'Setting', requiresProject: true } },
  { path: 'projects', name: 'projects', component: () => import('@/views/projects/index.vue'), meta: { title: '项目列表', icon: 'Menu' } },
  { path: 'help', name: 'help', component: () => import('@/views/help/index.vue'), meta: { title: '使用说明', icon: 'QuestionFilled' } }
]

/**
 * 按当前角色过滤菜单（PRD PJ-04）：无权限的菜单不显示。
 * meta.perm 缺省表示登录即可见（如项目列表、使用说明）；meta.isHide 的菜单始终隐藏；
 * meta.requiresProject 的菜单在未选择项目时隐藏；子菜单全部被过滤掉的父菜单不保留。
 */
export function visibleMenus(
  routes: RouteRecordRaw[],
  can: CanFn,
  options: { hasProject?: boolean } = {}
): RouteRecordRaw[] {
  const result: RouteRecordRaw[] = []
  for (const route of routes) {
    if (route.meta?.isHide) continue
    if (route.meta?.requiresProject && options.hasProject === false) continue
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
