import { beforeEach, describe, expect, it, vi } from 'vitest'

const http = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  patch: vi.fn(),
  delete: vi.fn(),
  request: vi.fn()
}))

vi.mock('./http', () => ({ http }))

import { platformAdminApi, tenantAdminApi } from './admin'

describe('平台/租户管理员接口', () => {
  it('为现有租户设置首个管理员', async () => {
    const payload = { email: 'user@example.com', existing: true }
    await platformAdminApi.assignAdmin('t1', payload)
    expect(http.post).toHaveBeenCalledWith('/platform/tenants/t1/admins', payload)
  })


  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue([])
    http.post.mockResolvedValue({})
  })

  it('平台管理员查询租户、创建租户与重发激活', async () => {
    await platformAdminApi.listTenants()
    expect(http.get).toHaveBeenCalledWith('/platform/tenants')

    await platformAdminApi.createTenant({ name: '客户A', adminName: '管理员', adminEmail: 'a@example.com' })
    expect(http.post).toHaveBeenCalledWith('/platform/tenants', {
      name: '客户A',
      adminName: '管理员',
      adminEmail: 'a@example.com'
    })

    await platformAdminApi.resendTenantAdminActivation('t1', 'u1')
    expect(http.post).toHaveBeenLastCalledWith('/platform/tenants/t1/admins/u1/resend-activation')
  })

  it('租户管理员查询账号、开通账号与重发激活', async () => {
    await tenantAdminApi.listAccounts()
    expect(http.get).toHaveBeenCalledWith('/tenant/accounts')

    await tenantAdminApi.createAccount({ email: 'e@example.com', name: '工程师' })
    expect(http.post).toHaveBeenCalledWith('/tenant/accounts', { email: 'e@example.com', name: '工程师' })

    await tenantAdminApi.resendActivation('u2')
    expect(http.post).toHaveBeenLastCalledWith('/tenant/accounts/u2/resend-activation')
  })
})
