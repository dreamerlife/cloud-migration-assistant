import { beforeEach, describe, expect, it, vi } from 'vitest'
import { makeMember, makeProject } from '@/test/factories'

const http = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  patch: vi.fn(),
  delete: vi.fn(),
  request: vi.fn()
}))

vi.mock('./http', () => ({ http }))

import { projectApi } from './projects'

describe('项目与成员接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue([])
    http.post.mockResolvedValue(makeProject())
    http.put.mockResolvedValue(makeProject())
    http.delete.mockResolvedValue(undefined)
  })

  it('项目列表、详情、创建、编辑', async () => {
    await projectApi.list()
    expect(http.get).toHaveBeenCalledWith('/projects')

    await projectApi.detail('p1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1')

    const payload = { name: '项目', customer: '客户', clouds: ['aliyun'], startDate: '2026-01-01', endDate: '2026-12-31' }
    await projectApi.create(payload)
    expect(http.post).toHaveBeenCalledWith('/projects', payload)

    await projectApi.update('p1', payload)
    expect(http.put).toHaveBeenCalledWith('/projects/p1', payload)
  })

  it('归档与取消归档', async () => {
    await projectApi.archive('p1')
    expect(http.post).toHaveBeenCalledWith('/projects/p1/archive')
    await projectApi.unarchive('p1')
    expect(http.post).toHaveBeenLastCalledWith('/projects/p1/unarchive')
  })

  it('成员列表、邀请、修改角色与移除', async () => {
    await projectApi.members('p1')
    expect(http.get).toHaveBeenCalledWith('/projects/p1/members')

    await projectApi.invite('p1', { email: 'a@b.c', roles: ['CUSTOMER'] })
    expect(http.post).toHaveBeenCalledWith('/projects/p1/members', { email: 'a@b.c', roles: ['CUSTOMER'] })

    await projectApi.updateRoles('p1', 'u1', ['ARCHITECT'])
    expect(http.put).toHaveBeenCalledWith('/projects/p1/members/u1', { roles: ['ARCHITECT'] })

    await projectApi.removeMember('p1', 'u1')
    expect(http.delete).toHaveBeenCalledWith('/projects/p1/members/u1')
  })

  it('返回结构由请求层解包', async () => {
    http.get.mockResolvedValue([makeMember()])
    const members = await projectApi.members('p1')
    expect(members[0].email).toBe('member@example.com')
  })
})
