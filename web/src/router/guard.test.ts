import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory } from 'vue-router'
import { authGuard, createAppRouter } from './index'
import { useSession } from '@/stores/session'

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
  })

  it('已登录访问登录页回到 redirect 指定页', async () => {
    useSession().setToken('t')
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?redirect=/survey')
    expect(router.currentRoute.value.fullPath).toBe('/survey')
  })

  it('redirect 非法时回到首页', async () => {
    useSession().setToken('t')
    const router = createAppRouter(createMemoryHistory())
    await router.push('/login?redirect=//evil.com')
    expect(router.currentRoute.value.fullPath).toBe('/')
    await router.push('/login?redirect=/login')
    expect(router.currentRoute.value.fullPath).toBe('/')
  })

  it('已登录访问无权限菜单跳转使用说明', async () => {
    const session = useSession()
    session.setToken('t')
    session.setRole('CUSTOMER')
    const router = createAppRouter(createMemoryHistory())
    await router.push('/discovery-tasks')
    expect(router.currentRoute.value.name).toBe('help')
    await router.push('/assessment')
    expect(router.currentRoute.value.name).toBe('assessment')
  })

  it('authGuard 放行有权限访问', () => {
    const to = {
      meta: { perm: 'VIEW' },
      fullPath: '/assessment',
      name: 'assessment',
      query: {}
    }
    expect(authGuard(to, { isAuthenticated: true, can: () => true })).toBe(true)
    expect(authGuard(to, { isAuthenticated: true, can: () => false })).toEqual({ name: 'help' })
    expect(authGuard({ ...to, meta: { public: true } }, { isAuthenticated: false, can: () => false })).toBe(true)
  })
})
