import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { makeTokens, makeUser } from '@/test/factories'

const authApi = vi.hoisted(() => ({ acceptInvitation: vi.fn() }))
const loadSession = vi.hoisted(() => vi.fn())

vi.mock('@/api/auth', () => ({ authApi }))
vi.mock('@/stores/bootstrap', () => ({ loadSession }))

import InviteView from './index.vue'

function mountInvite(): { wrapper: ReturnType<typeof mount>; router: Router } {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'home', component: { render: () => null } },
      { path: '/platform/tenants', name: 'platform-tenants', component: { render: () => null } },
      { path: '/projects', name: 'projects', component: { render: () => null } },
      { path: '/tenant/accounts', name: 'tenant-accounts', component: { render: () => null } },
      { path: '/invitations/:token', name: 'invite', component: InviteView }
    ]
  })
  const wrapper = mount(InviteView, { global: { plugins: [router] } })
  return { wrapper, router }
}

async function fill(wrapper: ReturnType<typeof mount>, password = 'new-password-1') {
  const inputs = wrapper.findAll('input')
  await inputs[0].setValue(password)
  await inputs[1].setValue(password)
}

describe('设置密码页（项目邀请与账号激活共用）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    authApi.acceptInvitation.mockResolvedValue(makeTokens())
    loadSession.mockResolvedValue(undefined)
  })

  it('租户管理员首次激活后进入项目列表', async () => {
    authApi.acceptInvitation.mockResolvedValue(makeTokens({ user: makeUser({ adminLevel: 'TENANT_ADMIN' }) }))
    const { wrapper, router } = mountInvite()
    await router.push('/invitations/token-1')
    await flushPromises()
    await fill(wrapper)
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()

    expect(authApi.acceptInvitation).toHaveBeenCalledWith('token-1', 'new-password-1')
    expect(router.currentRoute.value.name).toBe('projects')
  })

  it('普通受邀客户设置密码后回到首页', async () => {
    const { wrapper, router } = mountInvite()
    await router.push('/invitations/token-2')
    await flushPromises()
    await fill(wrapper)
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('home')
  })

  it('密码长度不足或两次不一致时不提交', async () => {
    const { wrapper, router } = mountInvite()
    await router.push('/invitations/token-3')
    await flushPromises()
    await fill(wrapper, 'short')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()
    expect(authApi.acceptInvitation).not.toHaveBeenCalled()

    const inputs = wrapper.findAll('input')
    await inputs[0].setValue('new-password-1')
    await inputs[1].setValue('other-password')
    await wrapper.find('button.el-button--primary').trigger('click')
    await flushPromises()
    expect(authApi.acceptInvitation).not.toHaveBeenCalled()
  })
})
