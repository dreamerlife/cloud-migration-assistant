import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { ApiError, ErrorCodes } from '@/api/error'
import type { PlatformTenant, TenantCreated } from '@/api/admin'

const management = vi.hoisted(() => vi.fn())
vi.mock('@/api/audit', () => ({ auditApi: { platform: management } }))
const adminApi = vi.hoisted(() => ({
  listTenants: vi.fn(),
  assignAdmin: vi.fn(),
  createTenant: vi.fn(),
  resendTenantAdminActivation: vi.fn()
}))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/api/admin', () => ({ platformAdminApi: adminApi }))
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

import TenantsView from './index.vue'

function makeTenant(overrides: Partial<PlatformTenant> = {}): PlatformTenant {
  return {
    id: 't1',
    name: '客户A',
    createdAt: '2026-12-29T00:00:00Z',
    adminUserId: 'u1',
    adminName: '管理员',
    adminEmail: 'admin@example.com',
    adminActivated: false,
    ...overrides
  }
}

function mountView() {
  return mount(TenantsView, {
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

describe('租户管理页', () => {
  it('管理审计按当前身份查询并隐藏项目导出按钮', async () => {
    management.mockResolvedValue({
      items: [{
        id: 'a1', createdAt: '2026-12-16T01:02:03Z', action: 'ACCOUNT_CREATE', actionLabel: '开通账号',
        actor: 'u-1', actorLabel: '平台管理员', target: 'u-2', targetLabel: 'user@example.com',
        detailSummary: '邮箱：user@example.com；身份：普通账号'
      }],
      total: 1
    })
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '管理审计').trigger('click')
    await flushPromises()
    expect(management).toHaveBeenCalledWith(expect.objectContaining({ page: 1, size: 20 }))
    expect(wrapper.text()).toContain('平台管理员')
    expect(wrapper.text()).toContain('开通账号')
    expect(wrapper.text()).not.toContain('u-2')
    expect(wrapper.text()).not.toContain('导出 CSV')
  })

  beforeEach(() => {
    vi.clearAllMocks()
    adminApi.listTenants.mockResolvedValue([makeTenant()])
    adminApi.createTenant.mockResolvedValue({
      tenantId: 't2',
      tenantName: '客户B',
      createdAt: '2026-12-29T00:00:00Z',
      admin: {
        id: 'u2',
        tenantId: 't2',
        email: 'b@example.com',
        name: '管理员B',
        adminLevel: 'TENANT_ADMIN',
        customerAccount: false,
        activated: false,
        createdAt: '2026-12-29T00:00:00Z'
      },
      activationUrl: 'https://console/invitations/token-b',
      mailSent: false
    } satisfies TenantCreated)
    adminApi.resendTenantAdminActivation.mockResolvedValue({
      activationUrl: 'https://console/invitations/new',
      mailSent: true
    })
  })

  it.each([true, false])('存量租户设置管理员，使用已有账号 %s', async existing => {
    adminApi.listTenants.mockResolvedValue([makeTenant({ adminUserId: null, adminEmail: null })])
    adminApi.assignAdmin.mockResolvedValue({ activationUrl: existing ? null : '/invitations/fixture', mailSent: false })
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '设置管理员').trigger('click')
    await flushPromises()
    if (existing) {
      wrapper.getComponent({ name: 'ElRadioGroup' }).vm.$emit('update:modelValue', true)
      await flushPromises()
    }
    const inputs = wrapper.findAll('.el-dialog input.el-input__inner')
    if (!existing) await inputs[0].setValue('管理')
    await inputs[inputs.length - 1].setValue('user@example.com')
    await dialogButton(wrapper, '确认设置').trigger('click')
    await flushPromises()
    expect(adminApi.assignAdmin).toHaveBeenCalledWith('t1', {
      existing, email: 'user@example.com', name: existing ? undefined : '管理'
    })
    if (existing) expect(message.success).toHaveBeenCalledWith('已设置租户管理员')
    else {
      expect(wrapper.text()).toContain('邮件未发送')
      expect(wrapper.get<HTMLInputElement>('.el-dialog input[readonly]').element.value)
        .toBe(window.location.origin + '/invitations/fixture')
    }
  })

  it('展示租户列表、管理员邮箱与激活状态', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(adminApi.listTenants).toHaveBeenCalled()
    expect(wrapper.text()).toContain('客户A')
    expect(wrapper.text()).toContain('admin@example.com')
    expect(wrapper.text()).toContain('待激活')
    expect(wrapper.text()).toContain('重发激活')
  })

  it('创建租户成功后展示激活链接并刷新列表', async () => {
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '创建租户').trigger('click')
    await flushPromises()
    const inputs = wrapper.find('.el-dialog').findAll('input')
    await inputs[0].setValue('客户B')
    await inputs[1].setValue('管理员B')
    await inputs[2].setValue('b@example.com')
    await dialogButton(wrapper, '创建').trigger('click')
    await flushPromises()

    expect(adminApi.createTenant).toHaveBeenCalledWith({
      name: '客户B',
      adminName: '管理员B',
      adminEmail: 'b@example.com'
    })
    expect((wrapper.find('.el-dialog input').element as HTMLInputElement).value).toBe('https://console/invitations/token-b')
    expect(wrapper.find('.el-dialog').text()).toContain('邮件未发送')
    expect(adminApi.listTenants).toHaveBeenCalledTimes(2)
  })

  it('创建失败时展示字段错误', async () => {
    adminApi.createTenant.mockRejectedValueOnce(
      new ApiError({
        code: ErrorCodes.BAD_REQUEST,
        message: '格式不正确',
        fieldErrors: [{ field: 'adminEmail', message: '格式不正确' }]
      })
    )
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '创建租户').trigger('click')
    await flushPromises()
    const inputs = wrapper.find('.el-dialog').findAll('input')
    await inputs[0].setValue('客户B')
    await inputs[1].setValue('管理员B')
    await inputs[2].setValue('bad')
    await dialogButton(wrapper, '创建').trigger('click')
    await flushPromises()

    await vi.waitFor(() => expect(wrapper.text()).toContain('格式不正确'))
  })

  it('重发激活展示新链接并刷新列表', async () => {
    const wrapper = mountView()
    await flushPromises()
    await button(wrapper, '重发激活').trigger('click')
    await flushPromises()

    expect(adminApi.resendTenantAdminActivation).toHaveBeenCalledWith('t1', 'u1')
    expect((wrapper.find('.el-dialog input').element as HTMLInputElement).value).toBe('https://console/invitations/new')
    expect(adminApi.listTenants).toHaveBeenCalledTimes(2)
  })

  it('已激活租户管理员不显示重发入口', async () => {
    adminApi.listTenants.mockResolvedValueOnce([makeTenant({ adminActivated: true })])
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('已激活')
    expect(wrapper.findAll('button').filter((item) => item.text().includes('重发激活'))).toHaveLength(0)
  })

  it('加载失败可重试', async () => {
    adminApi.listTenants.mockRejectedValueOnce(new Error('boom')).mockResolvedValueOnce([])
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('租户加载失败')
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('暂无租户')
  })
})
