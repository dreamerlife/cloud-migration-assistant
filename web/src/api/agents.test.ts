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

import { agentApi } from './agents'

describe('Agent 安装接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.post.mockResolvedValue({ id: 'token-1' })
  })

  it('停止、卸载并按控制指令查询回执', async () => {
    for (const action of ['stop', 'uninstall'] as const) {
      await agentApi.control('p', 'h', action)
      expect(http.post).toHaveBeenCalledWith('/projects/p/agents/control', { hostId: 'h', action })
    }
    await agentApi.controlStatus('p', 'c')
    expect(http.get).toHaveBeenCalledWith('/projects/p/agents/control/c')
  })

  it('生成 7 天安装令牌与一键安装命令', async () => {
    const payload = { nodeId: 'n1', maxUses: 20 }
    await agentApi.createInstallToken('p1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/agents/install-tokens', payload)
  })

  it('批量下发 Agent 提交协议、目标与凭据别名', async () => {
    const payload = {
      nodeId: 'n1',
      method: 'ssh',
      targets: ['10.0.0.1'],
      credentialAlias: 'prod-ssh',
      jumpHosts: [],
      concurrency: 20,
      fallbackToAgentless: true
    }
    await agentApi.deploy('p1', payload)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/agents/deploy', payload)
  })
})
