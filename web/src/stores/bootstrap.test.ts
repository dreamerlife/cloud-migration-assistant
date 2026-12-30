import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { makeProject, makeTokens, makeUser } from '@/test/factories'

const authApi = vi.hoisted(() => ({
  me: vi.fn(),
  logout: vi.fn(),
  login: vi.fn(),
  refresh: vi.fn(),
  acceptInvitation: vi.fn()
}))
const projectApi = vi.hoisted(() => ({ list: vi.fn() }))

vi.mock('@/api/auth', () => ({ authApi }))
vi.mock('@/api/projects', () => ({ projectApi }))

import { bootstrapSession, loadSession, logoutSession } from './bootstrap'
import { useSession } from './session'

describe('会话加载与退出', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    authApi.me.mockResolvedValue(makeUser())
    projectApi.list.mockResolvedValue([makeProject({ id: 'p1', roles: ['PM'] })])
    authApi.logout.mockResolvedValue(undefined)
  })

  it('loadSession 写入账号与项目并选中第一个项目', async () => {
    const session = useSession()
    await loadSession()
    expect(session.email).toBe('pm@example.com')
    expect(session.projectId).toBe('p1')
    expect(session.roles).toEqual(['PM'])
  })

  it('loadSession 写入账号管理身份', async () => {
    authApi.me.mockResolvedValue(makeUser({ adminLevel: 'TENANT_ADMIN' }))
    const session = useSession()
    await loadSession()
    expect(session.adminLevel).toBe('TENANT_ADMIN')
    expect(session.isTenantAdmin).toBe(true)
  })

  it('loadSession 失败时不抛出，保持原状态', async () => {
    authApi.me.mockRejectedValue(new Error('未登录'))
    const session = useSession()
    await expect(loadSession()).resolves.toBeUndefined()
    expect(session.projectId).toBe('')
    expect(session.ready).toBe(false)
  })

  it('bootstrapSession 无令牌时直接就绪', async () => {
    const session = useSession()
    await bootstrapSession()
    expect(session.ready).toBe(true)
    expect(authApi.me).not.toHaveBeenCalled()
  })

  it('bootstrapSession 有令牌时加载一次，并发调用共用同一次加载', async () => {
    const session = useSession()
    session.setToken('t')
    await Promise.all([bootstrapSession(), bootstrapSession()])
    expect(authApi.me).toHaveBeenCalledTimes(1)
    expect(projectApi.list).toHaveBeenCalledTimes(1)
    expect(session.ready).toBe(true)

    await bootstrapSession()
    expect(authApi.me).toHaveBeenCalledTimes(1)
  })

  it('logoutSession 清空会话并吊销刷新令牌', async () => {
    const session = useSession()
    session.applyTokens(makeTokens())
    await logoutSession()
    expect(session.token).toBe('')
    expect(session.refreshToken).toBe('')
    expect(authApi.logout).toHaveBeenCalledWith('refresh-1')
  })

  it('退出接口失败不阻塞退出', async () => {
    const session = useSession()
    session.applyTokens(makeTokens())
    authApi.logout.mockRejectedValue(new Error('令牌已失效'))
    await expect(logoutSession()).resolves.toBeUndefined()
    expect(session.isAuthenticated).toBe(false)
  })

  it('没有刷新令牌时不调用退出接口', async () => {
    useSession().setToken('t')
    await logoutSession()
    expect(authApi.logout).not.toHaveBeenCalled()
  })
})
