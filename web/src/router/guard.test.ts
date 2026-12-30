import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory } from 'vue-router'
import { authGuard, createAppRouter } from './index'
import { useSession } from '@/stores/session'
import { makeProject } from '@/test/factories'
import type { Role } from '@/types/role'

function signIn(role: Role = 'PM') {
  const session = useSession()
  session.setToken('t')
  session.setProjects([makeProject({ roles: [role] })])
  return session
}

describe('路由守卫', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('未登录访问受保护页面跳转登录并保留来源', async () => {
    const router = createAppRouter(createMemoryHistory())
    await router.push('/discovery-tasks?page=2')
    expect(router.currentRoute.value.name).toBe('login')
    expect(router.currentRoute.value.query.redirect).toBe('/discovery-tasks?page=2')
  })

  it('免登录路由可直接访问', async () => {
    const router = createAppRouter(createMemoryHistory())
    await router.push('/s/abc123')
    expect(router.currentRoute.value.name).toBe('survey-public')
    await router.push('/invitations/token-1')
    expect(router.currentRoute.value.name).toBe('invite')
  })

  it('已登录访问登录页回到 redirect 指定页', async () => {
    signIn()
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?redirect=/survey')
    expect(router.currentRoute.value.fullPath).toBe('/survey')
  })

  it('redirect 非法时回到首页', async () => {
    signIn()
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?redirect=//evil.com')
    expect(router.currentRoute.value.fullPath).toBe('/')
    await router.push('/login?redirect=/login')
    expect(router.currentRoute.value.fullPath).toBe('/')
  })

  it('已登录访问无权限菜单跳转使用说明', async () => {
    const session = signIn('CUSTOMER')
    const router = createAppRouter(createMemoryHistory())
    await router.push('/discovery-tasks')
    expect(router.currentRoute.value.name).toBe('help')
    // 客户只能查看已定版结果（PRD 2.1）
    await router.push('/assessment')
    expect(router.currentRoute.value.name).toBe('help')
    session.hasFrozenVersion = true
    await router.push('/assessment')
    expect(router.currentRoute.value.name).toBe('assessment')
  })

  it('未选择项目时需要项目上下文的页面跳项目列表', async () => {
    useSession().setToken('t')
    const router = createAppRouter(createMemoryHistory())
    await router.push('/project')
    expect(router.currentRoute.value.name).toBe('projects')
    // 不需要项目上下文的页面照常访问
    await router.push('/help')
    expect(router.currentRoute.value.name).toBe('help')
  })

  it('租户管理员按当前项目权限落地，仍能按深链打开账号管理', async () => {
    const session = signIn('ENGINEER')
    session.adminLevel = 'TENANT_ADMIN'
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?redirect=/')
    expect(router.currentRoute.value.name).toBe('dashboard')
    session.setProjects([])
    await router.push('/login')
    expect(router.currentRoute.value.name).toBe('projects')
    await router.push('/login?redirect=/tenant/accounts')
    expect(router.currentRoute.value.name).toBe('tenant-accounts')
  })

  it('管理员路由按账号管理身份放行，其他身份跳转使用说明', async () => {
    const session = signIn()
    session.adminLevel = 'PLATFORM_ADMIN'
    const router = createAppRouter(createMemoryHistory())
    await router.push('/platform/tenants')
    expect(router.currentRoute.value.name).toBe('platform-tenants')
    await router.push('/tenant/accounts')
    expect(router.currentRoute.value.name).toBe('help')

    session.adminLevel = 'TENANT_ADMIN'
    await router.push('/tenant/accounts')
    expect(router.currentRoute.value.name).toBe('tenant-accounts')
    await router.push('/platform/tenants')
    expect(router.currentRoute.value.name).toBe('help')

    session.adminLevel = null
    await router.push('/platform/tenants')
    expect(router.currentRoute.value.name).toBe('help')
  })

  it('已登录平台管理员访问登录页跳转租户管理', async () => {
    const session = signIn()
    session.adminLevel = 'PLATFORM_ADMIN'
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login')
    expect(router.currentRoute.value.fullPath).toBe('/platform/tenants')
  })

  it('beforeGuard 在权限判断前执行', async () => {
    const session = useSession()
    session.setToken('t')
    const router = createAppRouter(createMemoryHistory(), async () => {
      session.setProjects([makeProject({ id: 'p9', roles: ['ENGINEER'] })])
    })
    await router.push('/discovery-tasks')
    expect(router.currentRoute.value.name).toBe('discovery-tasks')
    expect(session.projectId).toBe('p9')
  })

  it('authGuard 放行有权限访问', () => {
    const to = {
      meta: { perm: 'VIEW' },
      fullPath: '/assessment',
      name: 'assessment',
      query: {}
    }
    expect(authGuard(to, { isAuthenticated: true, projectId: 'p1', can: () => true })).toBe(true)
    expect(authGuard(to, { isAuthenticated: true, projectId: 'p1', can: () => false })).toEqual({ name: 'help' })
    expect(
      authGuard({ ...to, meta: { public: true } }, { isAuthenticated: false, projectId: '', can: () => false })
    ).toBe(true)
    expect(
      authGuard({ ...to, meta: { requiresProject: true } }, { isAuthenticated: true, projectId: '', can: () => true })
    ).toEqual({ name: 'projects' })
  })
})
