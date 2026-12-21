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

import { hostApi } from './hosts'

describe('资源清单接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  })

  it('分页筛选列表', async () => {
    await hostApi.list('p1', { page: 2, size: 50, keyword: 'db', source: 'ssh', appId: 'a1', tag: '闲置' })
    expect(http.get).toHaveBeenCalledWith('/projects/p1/hosts', {
      params: { page: 2, size: 50, keyword: 'db', source: 'ssh', appId: 'a1', tag: '闲置' }
    })
  })

  it('主机详情与筛选项', async () => {
    await hostApi.detail('p1', 'h1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/hosts/h1')

    await hostApi.filters('p1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/hosts/filters')
  })

  it('下载 sudoers 片段返回纯文本', async () => {
    await hostApi.sudoers('p1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/hosts/sudoers', { responseType: 'text' })
  })
})
