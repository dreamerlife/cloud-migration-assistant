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

import { FAILURE_REASON_LABEL, SAMPLING_REASON_LABEL, SAMPLING_STATUS_LABEL, TASK_STATUS_LABEL, isTerminalStatus, taskApi, type CollectTaskPayload } from './collectTasks'

describe('采集任务接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
    http.post.mockResolvedValue({ id: 't1', name: '任务' })
  })

  it('列表分页、详情与创建', async () => {
    await taskApi.list('p1', { page: 2, size: 50 })
    expect(http.get).toHaveBeenCalledWith('/projects/p1/collect-tasks', { params: { page: 2, size: 50 } })

    await taskApi.detail('p1', 't1')
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/collect-tasks/t1')

    const payload: CollectTaskPayload = {
      name: '生产采集',
      nodeId: 'n1',
      method: 'ssh',
      targets: ['10.0.0.1'],
      credentialAlias: 'prod-ssh',
      jumpHosts: [{ address: 'jump:22', credentialAlias: 'jump-ssh' }],
      items: ['system'],
      perfDays: 14,
      concurrency: 50
    }
    await taskApi.create('p1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/collect-tasks', payload)
  })

  it('重试失败主机与取消任务', async () => {
    const payload = { targets: ['web-01'], credentialAlias: 'replacement' }
    await taskApi.retry('p1', 't1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/collect-tasks/t1/retry', payload)

    await taskApi.cancel('p1', 't1')
    expect(http.post).toHaveBeenLastCalledWith('/projects/p1/collect-tasks/t1/cancel')
  })

  it('删除已结束任务', async () => {
    await taskApi.remove('p1', 't1')
    expect(http.delete).toHaveBeenCalledWith('/projects/p1/collect-tasks/t1')
  })

  it('终态判定', () => {
    expect(isTerminalStatus('pending')).toBe(false)
    expect(isTerminalStatus('running')).toBe(false)
    expect(isTerminalStatus('completed')).toBe(true)
    expect(isTerminalStatus('failed')).toBe(true)
    expect(isTerminalStatus('cancelled')).toBe(true)
    expect(isTerminalStatus('stopped')).toBe(true)
  })

  it('后端状态与原因词表均有中文映射，避免原样透出英文编码', () => {
    const failures = ['credential_invalid', 'network_unreachable', 'connect_timeout', 'permission_denied',
      'winrm_disabled', 'os_unsupported', 'cancelled', 'unknown']
    const reasons = ['authorization_expired', 'credential_invalid', 'credential_version_mismatch', 'os_unsupported',
      'network_unreachable', 'connect_timeout', 'timeout', 'permission_denied', 'winrm_disabled', 'no_metrics',
      'sample_failed', 'capacity_exceeded', 'agent_takeover', 'already_sampling', 'binding_missing', 'cancelled',
      'opener_unavailable', 'unsupported_method', 'manual', 'project_archived', 'unknown']
    const statuses = ['pending', 'running', 'completed', 'failed', 'cancelled', 'stopped']
    const samplingStatuses = ['pending', 'running', 'degraded', 'stopping', 'completed', 'stopped', 'failed']
    failures.forEach((code) => expect(FAILURE_REASON_LABEL[code], code).toBeTruthy())
    reasons.forEach((code) => expect(SAMPLING_REASON_LABEL[code], code).toBeTruthy())
    statuses.forEach((code) => expect(TASK_STATUS_LABEL[code], code).toBeTruthy())
    samplingStatuses.forEach((code) => expect(SAMPLING_STATUS_LABEL[code], code).toBeTruthy())
  })
})
