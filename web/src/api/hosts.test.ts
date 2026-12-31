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

import { HOST_AGENT_STATUS_LABEL, agentControlDisabledReason, hostAgentState, hostApi, hostFlagTagType } from './hosts'

describe('资源清单接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue({ items: [], total: 0, page: 1, size: 20 })
  })

  it('分页筛选列表', async () => {
    await hostApi.list('p1', { page: 2, size: 50, keyword: 'db', source: 'ssh', appId: 'a1', tag: '闲置', powerStatus: 'running', agentStatus: 'none' })
    expect(http.get).toHaveBeenCalledWith('/projects/p1/hosts', {
      params: { page: 2, size: 50, keyword: 'db', source: 'ssh', appId: 'a1', tag: '闲置', powerStatus: 'running', agentStatus: 'none' }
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

  it('查询主机性能曲线与标签颜色映射', async () => {
    await hostApi.metrics('p1', 'h1', { days: 7, metrics: 'cpu,mem' })
    expect(http.get).toHaveBeenLastCalledWith('/projects/p1/hosts/h1/metrics', {
      params: { days: 7, metrics: 'cpu,mem' }
    })
    expect(hostFlagTagType('高负载')).toBe('danger')
    expect(hostFlagTagType('磁盘瓶颈')).toBe('warning')
    expect(hostFlagTagType('闲置')).toBe('info')
    expect(hostFlagTagType('未知标签')).toBe('info')
  })

  it('Agent 状态与历史来源解耦判定并给出控制禁用原因', () => {
    expect(hostAgentState({ sources: ['agent'], agentStatus: 'uninstalled' })).toBe('uninstalled')
    expect(hostAgentState({ sources: ['agent', 'ssh'], agentStatus: 'stopped' })).toBe('stopped')
    expect(hostAgentState({ sources: ['agent'], agentStatus: 'installed' })).toBe('installed')
    expect(hostAgentState({ sources: ['ssh'], agentStatus: 'installed' })).toBe('installed')
    // 旧接口未返回 agentStatus 时以历史来源兼容 Agent 主机
    expect(hostAgentState({ sources: ['ssh', 'agent'] })).toBe('installed')
    expect(hostAgentState({ sources: ['agent'], agentStatus: null })).toBe('none')
    expect(hostAgentState({ sources: ['ssh'], agentStatus: null })).toBe('none')
    expect(HOST_AGENT_STATUS_LABEL).toMatchObject({ installed: '已安装', stopped: '已停止', uninstalled: '已卸载' })
    expect(agentControlDisabledReason({ sources: ['agent'], agentStatus: 'uninstalled' })).toBe('Agent 已卸载')
    expect(agentControlDisabledReason({ sources: ['agent'], agentStatus: 'stopped' })).toContain('Agent 已停止')
    expect(agentControlDisabledReason({ sources: ['agent'], agentStatus: 'installed' })).toBe('')
  })
})
