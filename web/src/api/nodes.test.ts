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

import { nodeApi } from './nodes'

describe('节点管理接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue([])
    http.post.mockResolvedValue({ token: 'plain-token', mode: 'collect', expiresAt: '2026-12-17T00:00:00Z' })
    http.delete.mockResolvedValue(undefined)
  })

  it('节点列表与接入信息', async () => {
    await nodeApi.list('p1')
    expect(http.get).toHaveBeenCalledWith('/projects/p1/nodes')

    await nodeApi.registrationInfo('p1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/nodes/registration-info')
  })

  it('生成注册令牌与注销节点', async () => {
    const token = await nodeApi.createToken('p1', 'migrate')
    expect(http.post).toHaveBeenCalledWith('/projects/p1/nodes/registration-tokens', { mode: 'migrate' })
    expect(token.token).toBe('plain-token')

    await nodeApi.revoke('p1', 'n1')
    expect(http.delete).toHaveBeenCalledWith('/projects/p1/nodes/n1')
  })

  it('返回结构由请求层解包', async () => {
    http.get.mockResolvedValue([{ id: 'n1', name: '采集节点-1', online: true }])
    const nodes = await nodeApi.list('p1')
    expect(nodes[0].name).toBe('采集节点-1')
  })
})
