import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { ApiError, ErrorCodes } from '@/api/error'
import { makeTokens } from '@/test/factories'

const authApi = vi.hoisted(() => ({ login: vi.fn() }))
const loadSession = vi.hoisted(() => vi.fn())

vi.mock('@/api/auth', () => ({ authApi }))
vi.mock('@/stores/bootstrap', () => ({ loadSession }))

import LoginView from './index.vue'
import { useSession } from '@/stores/session'

function mountLogin(): { wrapper: ReturnType<typeof mount>; router: Router } {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'home', component: { render: () => null } },
      { path: '/survey', name: 'survey', component: { render: () => null } },
      { path: '/login', name: 'login', component: LoginView }
    ]
  })
  const wrapper = mount(LoginView, { global: { plugins: [router] } })
  return { wrapper, router }
}

async function fill(wrapper: ReturnType<typeof mount>, email: string, password: string) {
  const inputs = wrapper.findAll('input')
  await inputs[0].setValue(email)
  await inputs[1].setValue(password)
}

describe('登录页', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    authApi.login.mockResolvedValue(makeTokens())
    loadSession.mockResolvedValue(undefined)
  })

  it('提交邮箱与密码，写入会话并跳转', async () => {
    const { wrapper, router } = mountLogin()
    await fill(wrapper, 'pm@example.com', 'secret')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()

    expect(authApi.login).toHaveBeenCalledWith({ email: 'pm@example.com', password: 'secret', tenantId: undefined })
    expect(loadSession).toHaveBeenCalled()
    expect(useSession().token).toBe('access-1')
    expect(router.currentRoute.value.name).toBe('home')
  })

  it('登录失败时展示后端提示与字段错误', async () => {
    authApi.login.mockRejectedValue(
      new ApiError({ code: ErrorCodes.BAD_REQUEST, message: '该邮箱存在于多个租户', fieldErrors: [{ field: 'tenantId', message: '不能为空' }] })
    )
    const { wrapper } = mountLogin()
    await fill(wrapper, 'pm@example.com', 'secret')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('该邮箱存在于多个租户')
    // 出现租户输入框
    expect(wrapper.findAll('input')).toHaveLength(3)
    expect(useSession().isAuthenticated).toBe(false)
  })

  it('多租户邮箱第二次登录带上租户标识', async () => {
    authApi.login
      .mockRejectedValueOnce(
        new ApiError({ code: ErrorCodes.BAD_REQUEST, message: '该邮箱存在于多个租户', fieldErrors: [{ field: 'tenantId', message: '不能为空' }] })
      )
      .mockResolvedValue(makeTokens())
    const { wrapper } = mountLogin()
    await fill(wrapper, 'pm@example.com', 'secret')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()

    const inputs = wrapper.findAll('input')
    await inputs[2].setValue('tenant-1')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()

    expect(authApi.login).toHaveBeenLastCalledWith({ email: 'pm@example.com', password: 'secret', tenantId: 'tenant-1' })
  })

  it('按 redirect 跳转来源页', async () => {
    const { wrapper, router } = mountLogin()
    await router.replace('/login?redirect=/survey')
    await fill(wrapper, 'pm@example.com', 'secret')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/survey')
  })
})
