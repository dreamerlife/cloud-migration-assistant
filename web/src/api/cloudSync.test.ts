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

import { CLOUD_REGION_OPTIONS, cloudRegionLabel, cloudTargetLabel, cloudSyncApi, matchesRegion } from './cloudSync'

describe('云 API 同步接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.post.mockResolvedValue({ id: 't1' })
    http.get.mockResolvedValue([])
  })

  it('同码地域按厂商解析，未知编码保持原文，天翼云仅列长沙42', () => {
    expect(CLOUD_REGION_OPTIONS.ctyun).toEqual([{ value: '200000002401', label: '长沙42' }])
    expect(cloudRegionLabel('huawei', 'ap-southeast-1')).toBe('香港')
    expect(cloudRegionLabel('aliyun', 'ap-southeast-1')).toBe('新加坡')
    expect(cloudRegionLabel('aliyun', 'oss-cn-hangzhou')).toBe('杭州')
    expect(cloudRegionLabel('tencent', 'ap-chongqing')).toBe('重庆')
    expect(cloudRegionLabel('ctyun', 'unknown-region')).toBe('unknown-region')
    expect(cloudTargetLabel('ctyun:200000002401')).toBe('天翼云 · 长沙42')
    expect(cloudTargetLabel('10.0.0.1:22')).toBe('10.0.0.1:22')
    expect(matchesRegion('长沙42', '200000002401', '长沙')).toBe(true)
    expect(matchesRegion('长沙42', '200000002401', '2401')).toBe(true)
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
