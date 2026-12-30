import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { ApiError, ErrorCodes } from '@/api/error'
import type { AdminAccount } from '@/api/admin'

const management = vi.hoisted(() => vi.fn())
vi.mock('@/api/audit', () => ({ auditApi: { tenant: management } }))
const adminApi = vi.hoisted(() => ({
  listAccounts: vi.fn(),
  createAccount: vi.fn(),
  resendActivation: vi.fn()
}))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/api/admin', () => ({ tenantAdminApi: adminApi }))
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

import AccountsView from './index.vue'

function makeAccount(overrides: Partial<AdminAccount> = {}): AdminAccount {
  return {
    id: 'u1',
    tenantId: 't1',
    email: 'engineer@example.com',
    name: '交付工程师',
    adminLevel: null,
    customerAccount: false,
    activated: false,
    createdAt: '2026-12-29T00:00:00Z',
    ...overrides
  }
}

function mountView() {
  return mount(AccountsView, {
    global: { directives: { loading: ElLoadingDirective } }
  })
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

function dialogButton(wrapper: VueWrapper, text: string) {
  const found = wrapper.find('.el-dialog').findAll('button').find((item) => item.text().trim() === text)
  if (!found) throw new Error(`未找到弹窗按钮：${text}`)
  return found
}

describe('账号管理页', () => {
  it('管理审计按当前身份查询并隐藏项目导出按钮', async () => {
    management.mockResolvedValue({
      items: [{
        id: 'a1', createdAt: '2026-12-16T01:02:03Z', action: 'ACCOUNT_CREATE', actionLabel: '开通账号',
        actor: 'u-1', actorLabel: '租户管理员', target: 'u-2', targetLabel: 'user@example.com',
        detailSummary: '邮箱：user@example.com；身份：普通账号'
      }],
      total: 1
    })
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '管理审计').trigger('click')
    await flushPromises()
    expect(management).toHaveBeenCalledWith(expect.objectContaining({ page: 1, size: 20 }))
    expect(wrapper.text()).toContain('租户管理员')
    expect(wrapper.text()).not.toContain('u-2')
    expect(wrapper.text()).not.toContain('导出 CSV')
  })

  it('客户及租户管理员均无服务方重发入口', async () => {
    adminApi.listAccounts.mockResolvedValue([makeAccount({ customerAccount: true }),
      makeAccount({ id: 'u2', adminLevel: 'TENANT_ADMIN' })])
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('客户')
    expect(wrapper.text()).not.toContain('重发激活')
  })

  beforeEach(() => {
    vi.clearAllMocks()
    adminApi.listAccounts.mockResolvedValue([
      makeAccount({ id: 'admin', email: 'admin@example.com', name: '租户管理员', adminLevel: 'TENANT_ADMIN', activated: true }),
      makeAccount()
    ])
    adminApi.createAccount.mockResolvedValue({
      account: makeAccount({ id: 'u2', email: 'new@example.com', name: '新成员' }),
      activationUrl: 'https://console/invitations/token-new',
      mailSent: false
    })
    adminApi.resendActivation.mockResolvedValue({
      activationUrl: 'https://console/invitations/new',
      mailSent: true
    })
  })

  it('展示本租户账号、身份与状态', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(adminApi.listAccounts).toHaveBeenCalled()
    expect(wrapper.text()).toContain('租户管理员')
    expect(wrapper.text()).toContain('交付工程师')
    expect(wrapper.text()).toContain('engineer@example.com')
    expect(wrapper.text()).toContain('已激活')
    expect(wrapper.text()).toContain('待激活')
  })

  it('开通服务方账号成功后展示激活链接并刷新列表', async () => {
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '开通服务方账号').trigger('click')
    await flushPromises()
    const inputs = wrapper.find('.el-dialog').findAll('input')
    await inputs[0].setValue('新成员')
    await inputs[1].setValue('new@example.com')
    await dialogButton(wrapper, '开通').trigger('click')
    await flushPromises()

    expect(adminApi.createAccount).toHaveBeenCalledWith({ name: '新成员', email: 'new@example.com' })
    expect((wrapper.find('.el-dialog input').element as HTMLInputElement).value).toBe('https://console/invitations/token-new')
    expect(wrapper.find('.el-dialog').text()).toContain('邮件未发送')
    expect(adminApi.listAccounts).toHaveBeenCalledTimes(2)
  })

  it('开通失败时展示字段错误', async () => {
    adminApi.createAccount.mockRejectedValueOnce(
      new ApiError({
        code: ErrorCodes.BAD_REQUEST,
        message: '不能为空',
        fieldErrors: [{ field: 'name', message: '不能为空' }]
      })
    )
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '开通服务方账号').trigger('click')
    await flushPromises()
    const inputs = wrapper.find('.el-dialog').findAll('input')
    await inputs[0].setValue('新成员')
    await inputs[1].setValue('new@example.com')
    await dialogButton(wrapper, '开通').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('不能为空'))
  })

  it('重发激活展示新链接并刷新列表', async () => {
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '重发激活').trigger('click')
    await flushPromises()

    expect(adminApi.resendActivation).toHaveBeenCalledWith('u1')
    expect((wrapper.find('.el-dialog input').element as HTMLInputElement).value).toBe('https://console/invitations/new')
    expect(adminApi.listAccounts).toHaveBeenCalledTimes(2)
  })

  it('加载失败可重试，空态正确', async () => {
    adminApi.listAccounts.mockRejectedValueOnce(new Error('boom')).mockResolvedValueOnce([])
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('账号加载失败')
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('暂无账号')
  })
})
