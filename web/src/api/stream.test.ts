import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const refresh = vi.hoisted(() => vi.fn())

vi.mock('./http', () => ({ refreshAccessToken: refresh }))

import { handleFrame, subscribeCollectTaskStream, subscribeNodeStream, type StreamState } from './stream'
import { useSession } from '@/stores/session'

/** 构造一个可按块读取的伪响应，避免依赖 jsdom 下的 ReadableStream */
function fakeResponse(chunks: string[], status = 200): Response {
  const encoder = new TextEncoder()
  let index = 0
  const body = {
    getReader() {
      return {
        async read() {
          if (index >= chunks.length) return { done: true, value: undefined }
          return { done: false, value: encoder.encode(chunks[index++]) }
        }
      }
    }
  }
  return { status, ok: status >= 200 && status < 300, body } as unknown as Response
}

function headersOf(init: RequestInit | undefined): Record<string, string> {
  return (init?.headers ?? {}) as Record<string, string>
}

describe('SSE 帧解析', () => {
  it('忽略注释帧与空帧', () => {
    const onNodes = vi.fn()
    handleFrame(': ping', onNodes)
    handleFrame('', onNodes)
    expect(onNodes).not.toHaveBeenCalled()
  })

  it('解析 data 帧并回调节点列表', () => {
    const onNodes = vi.fn()
    handleFrame('data: [{"id":"n1","online":true}]', onNodes)
    expect(onNodes).toHaveBeenCalledWith([{ id: 'n1', online: true }])
  })

  it('拼接多行 data，非法 JSON 忽略', () => {
    const onNodes = vi.fn()
    handleFrame('data: [{"id":\ndata: "n1"}]', onNodes)
    expect(onNodes).toHaveBeenCalledWith([{ id: 'n1' }])

    handleFrame('data: not-json', onNodes)
    expect(onNodes).toHaveBeenCalledTimes(1)
  })
})

describe('节点状态订阅', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    setActivePinia(createPinia())
    refresh.mockResolvedValue(false)
  })

  it('带令牌与 Accept 订阅，并把帧转成节点列表', async () => {
    useSession().setToken('token-1')
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse(['data: [{"id":"n1"}]\n\n']))
    const onNodes = vi.fn()

    const stop = subscribeNodeStream('p1', onNodes, { fetchImpl, reconnectDelay: () => 10000 })

    await vi.waitFor(() => expect(onNodes).toHaveBeenCalledWith([{ id: 'n1' }]))
    const [url, init] = fetchImpl.mock.calls[0]
    expect(url).toBe('/api/v1/stream/nodes?projectId=p1')
    expect(headersOf(init).Authorization).toBe('Bearer token-1')
    expect(headersOf(init).Accept).toContain('text/event-stream')
    expect(headersOf(init).Accept).toContain('application/json')
    stop()
  })

  it('跨帧边界的数据也能正确解析', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse(['data: [{"id":', '"n1"}]\n\n']))
    const onNodes = vi.fn()

    const stop = subscribeNodeStream('p1', onNodes, { fetchImpl, reconnectDelay: () => 10000 })

    await vi.waitFor(() => expect(onNodes).toHaveBeenCalledWith([{ id: 'n1' }]))
    stop()
  })

  it('连接结束后自动重连', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse(['data: []\n\n']))
    const states: StreamState[] = []

    const stop = subscribeNodeStream('p1', vi.fn(), {
      fetchImpl,
      reconnectDelay: () => 1,
      onStateChange: (state) => states.push(state)
    })

    await vi.waitFor(() => expect(fetchImpl.mock.calls.length).toBeGreaterThanOrEqual(2))
    expect(states).toContain('open')
    expect(states).toContain('reconnecting')
    stop()
  })

  it('401 时刷新令牌后立即重连', async () => {
    refresh.mockResolvedValue(true)
    const fetchImpl = vi
      .fn()
      .mockResolvedValueOnce(fakeResponse([], 401))
      .mockResolvedValue(fakeResponse(['data: []\n\n']))

    const stop = subscribeNodeStream('p1', vi.fn(), { fetchImpl, reconnectDelay: () => 10000 })

    await vi.waitFor(() => expect(fetchImpl).toHaveBeenCalledTimes(2))
    expect(refresh).toHaveBeenCalledTimes(1)
    stop()
  })

  it('刷新失败时停止重连并回调错误', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse([], 401))
    const onError = vi.fn()
    const states: StreamState[] = []

    const stop = subscribeNodeStream('p1', vi.fn(), {
      fetchImpl,
      reconnectDelay: () => 0,
      onError,
      onStateChange: (state) => states.push(state)
    })

    await vi.waitFor(() => expect(onError).toHaveBeenCalled())
    expect(fetchImpl).toHaveBeenCalledTimes(1)
    expect(states.at(-1)).toBe('closed')
    stop()
  })

  it('非 2xx 响应回调错误并重连', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse([], 500))
    const onError = vi.fn()

    const stop = subscribeNodeStream('p1', vi.fn(), { fetchImpl, reconnectDelay: () => 0, onError })

    await vi.waitFor(() => expect(onError).toHaveBeenCalled())
    expect(fetchImpl.mock.calls.length).toBeGreaterThanOrEqual(1)
    stop()
  })

  it('取消订阅后不再重连', async () => {
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse(['data: []\n\n']))

    const stop = subscribeNodeStream('p1', vi.fn(), { fetchImpl, reconnectDelay: () => 50 })
    await vi.waitFor(() => expect(fetchImpl).toHaveBeenCalledTimes(1))
    stop()

    await new Promise((resolve) => setTimeout(resolve, 120))
    expect(fetchImpl).toHaveBeenCalledTimes(1)
  })

  it('采集任务推送使用任务流地址与相同鉴权头', async () => {
    useSession().setToken('token-2')
    const fetchImpl = vi.fn().mockResolvedValue(fakeResponse(['data: [{"id":"t1","status":"running"}]\n\n']))
    const onTasks = vi.fn()

    const stop = subscribeCollectTaskStream('p1', onTasks, { fetchImpl, reconnectDelay: () => 10000 })

    await vi.waitFor(() => expect(onTasks).toHaveBeenCalledWith([{ id: 't1', status: 'running' }]))
    const [url, init] = fetchImpl.mock.calls[0]
    expect(url).toBe('/api/v1/stream/projects/p1/collect-tasks')
    expect(headersOf(init).Authorization).toBe('Bearer token-2')
    expect(headersOf(init).Accept).toContain('text/event-stream')
    expect(headersOf(init).Accept).toContain('application/json')
    stop()
  })
})
