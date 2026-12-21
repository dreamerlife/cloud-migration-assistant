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

import { cloudSyncApi } from './cloudSync'

describe('云 API 同步接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.post.mockResolvedValue({ id: 't1' })
    http.get.mockResolvedValue([])
  })

  it('触发同步只提交凭据别名与地域', async () => {
    const payload = {
      nodeId: 'n1',
      provider: 'aliyun',
      regions: ['cn-hangzhou'],
      credentialAlias: 'ro-ak',
      perfDays: 14
    }
    await cloudSyncApi.trigger('p1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/cloud-sync', payload)
  })

  it('查询云资源与缺失项支持筛选', async () => {
    await cloudSyncApi.listResources('p1', { provider: 'tencent', resourceKind: 'bucket' })
    expect(http.get).toHaveBeenCalledWith('/projects/p1/cloud-resources', {
      params: { provider: 'tencent', resourceKind: 'bucket' }
    })

    await cloudSyncApi.listSupplements('p1', 'tencent')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/cloud-supplements', {
      params: { provider: 'tencent' }
    })

    await cloudSyncApi.listSupplements('p1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/cloud-supplements', { params: {} })
  })
})
