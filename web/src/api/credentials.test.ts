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

import { credentialApi } from './credentials'

describe('凭据接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue([])
    http.post.mockResolvedValue({ alias: 'prod-ssh', type: 'ssh_key', nodeId: 'n1' })
  })

  it('凭据列表只返回元数据', async () => {
    await credentialApi.list('p1')
    expect(http.get).toHaveBeenCalledWith('/projects/p1/credentials')
  })

  it('录入凭据只把明文放进请求体', async () => {
    const payload = {
      alias: 'prod-ssh',
      nodeId: 'n1',
      type: 'ssh_key',
      username: 'readonly',
      secret: '-----BEGIN OPENSSH PRIVATE KEY-----',
      passphrase: 'secret-passphrase',
      autoDelete: true
    }
    await credentialApi.save('p1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/credentials', payload)
  })
})
