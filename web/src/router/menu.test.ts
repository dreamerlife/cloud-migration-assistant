import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { RouteRecordRaw } from 'vue-router'
import { menuRoutes, visibleMenus } from './menu'
import { useSession } from '@/stores/session'
import { makeProject } from '@/test/factories'
import type { Perm, Role } from '@/types/role'

function menuNames(role: Role | '', options: { archived?: boolean; frozen?: boolean } = {}): string[] {
  const session = useSession()
  if (role) {
    session.setProjects([makeProject({ roles: [role], status: options.archived ? 'archived' : 'active' })])
    session.hasFrozenVersion = !!options.frozen
  }
  return visibleMenus(menuRoutes, (perm: Perm) => session.can(perm), {
    hasProject: !!session.projectId,
    adminLevel: session.adminLevel
  }).map((route) => String(route.name))
}

describe('菜单按角色过滤（PRD 2.1、PJ-04）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('交付工程师可见全部菜单', () => {
    expect(menuNames('ENGINEER')).toEqual([
      'dashboard',
      'discovery-tasks',
      'discovery-inventory',
      'survey',
      'assessment',
      'migration',
      'project',
      'projects',
      'help'
    ])
  })

  it('迁移架构师与项目经理可见全部菜单', () => {
    expect(menuNames('ARCHITECT')).toHaveLength(9)
    expect(menuNames('PM')).toHaveLength(9)
  })

  it('客户只看到问卷与不按项目授权的菜单', () => {
    expect(menuNames('CUSTOMER')).toEqual(['survey', 'project', 'projects', 'help'])
  })

  it('客户定版后可见资源清单与评估规划', () => {
    expect(menuNames('CUSTOMER', { frozen: true })).toEqual([
      'discovery-inventory',
      'survey',
      'assessment',
      'project',
      'projects',
      'help'
    ])
  })

  it('归档项目隐藏写权限菜单，保留只读菜单', () => {
    expect(menuNames('PM', { archived: true })).toEqual([
      'dashboard',
      'discovery-tasks',
      'discovery-inventory',
      'assessment',
      'migration',
      'project',
      'projects',
      'help'
    ])
  })

  it('未选择项目时只保留项目列表与使用说明', () => {
    expect(menuNames('')).toEqual(['projects', 'help'])
  })

  it('平台管理员只看到租户管理，租户管理员只看到账号管理', () => {
    const session = useSession()
    session.setToken('t')
    session.adminLevel = 'PLATFORM_ADMIN'
    expect(visibleMenus(menuRoutes, (perm: Perm) => session.can(perm), {
      hasProject: false,
      adminLevel: session.adminLevel
    }).map((route) => String(route.name))).toEqual(['platform-tenants', 'projects', 'help'])

    session.adminLevel = 'TENANT_ADMIN'
    expect(visibleMenus(menuRoutes, (perm: Perm) => session.can(perm), {
      hasProject: false,
      adminLevel: session.adminLevel
    }).map((route) => String(route.name))).toEqual(['projects', 'tenant-accounts', 'help'])
  })

  it('租户管理员有项目时，工作台在前，账号管理位于项目列表与使用说明之间', () => {
    const session = useSession()
    session.setProjects([makeProject({ roles: ['ENGINEER', 'PM'] })])
    const menus = visibleMenus(menuRoutes, p => session.can(p), { hasProject: true, adminLevel: 'TENANT_ADMIN' })
    expect(menus[0].name).toBe('dashboard')
    expect(menus.slice(-3).map(item => item.name)).toEqual(['projects', 'tenant-accounts', 'help'])
  })

  it('isHide 菜单始终隐藏，子菜单全部被过滤时父菜单不保留', () => {
    const stub = { render: () => null }
    const routes: RouteRecordRaw[] = [
      { path: 'a', name: 'a', component: stub, meta: { isHide: true } },
      { path: 'b', name: 'b', component: stub, meta: { perm: 'TASK' } },
      {
        path: 'group',
        name: 'group',
        children: [
          { path: 'c', name: 'c', component: stub, meta: { perm: 'TASK' } },
          { path: 'd', name: 'd', component: stub, meta: { perm: 'ADJUST' } }
        ]
      },
      { path: 'e', name: 'e', component: stub }
    ]
    const visible = visibleMenus(routes, (perm) => perm === 'TASK')
    expect(visible.map((route) => route.name)).toEqual(['b', 'group', 'e'])
    expect(visible[1].children?.map((child) => child.name)).toEqual(['c'])

    const none = visibleMenus(routes, () => false)
    expect(none.map((route) => route.name)).toEqual(['e'])
  })

  it('未选择项目时隐藏需要项目上下文的菜单', () => {
    const stub = { render: () => null }
    const routes: RouteRecordRaw[] = [
      { path: 'a', name: 'a', component: stub, meta: { requiresProject: true } },
      { path: 'b', name: 'b', component: stub }
    ]
    expect(visibleMenus(routes, () => true, { hasProject: false }).map((route) => route.name)).toEqual(['b'])
    expect(visibleMenus(routes, () => true, { hasProject: true }).map((route) => route.name)).toEqual(['a', 'b'])
  })
})
