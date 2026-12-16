import { beforeEach, describe, expect, it, vi } from 'vitest'
import { makeTokens } from '@/test/factories'

const http = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  patch: vi.fn(),
  delete: vi.fn(),
  request: vi.fn()
}))

vi.mock('./http', () => ({ http }))

import { authApi } from './auth'

describe('认证接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.post.mockResolvedValue(makeTokens())
    http.get.mockResolvedValue(makeTokens().user)
  })

  it('登录提交邮箱、密码与可选租户，错误由表单展示', async () => {
    const result = await authApi.login({ email: 'pm@example.com', password: 'secret', tenantId: 't1' })
    expect(http.post).toHaveBeenCalledWith(
      '/auth/login',
      { email: 'pm@example.com', password: 'secret', tenantId: 't1' },
      { skipErrorMessage: true }
    )
    expect(result.accessToken).toBe('access-1')

    await authApi.login({ email: 'pm@example.com', password: 'secret' })
    expect(http.post).toHaveBeenLastCalledWith(
      '/auth/login',
      { email: 'pm@example.com', password: 'secret' },
      { skipErrorMessage: true }
    )
  })

  it('刷新与退出提交刷新令牌', async () => {
    await authApi.refresh('refresh-1')
    expect(http.post).toHaveBeenCalledWith('/auth/refresh', { refreshToken: 'refresh-1' }, { skipErrorMessage: true })
    await authApi.logout('refresh-1')
    expect(http.post).toHaveBeenLastCalledWith('/auth/logout', { refreshToken: 'refresh-1' }, { skipErrorMessage: true })
  })

  it('当前用户与接受邀请', async () => {
    await authApi.me()
    expect(http.get).toHaveBeenCalledWith('/auth/me', { skipErrorMessage: true })

    await authApi.acceptInvitation('tok en/1', 'password-1')
    expect(http.post).toHaveBeenCalledWith(
      '/auth/invitations/tok%20en%2F1/accept',
      { password: 'password-1' },
      { skipErrorMessage: true }
    )
  })
})
