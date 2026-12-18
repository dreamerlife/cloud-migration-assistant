import { useSession } from '@/stores/session'
import { refreshAccessToken } from './http'
import type { NodeInfo } from './nodes'
import type { CollectTask } from './collectTasks'

/**
 * 实时推送客户端（T1-12 节点状态、T2-07/T2-10 采集任务进度）。
 *
 * 用 fetch + ReadableStream 而不是 EventSource：EventSource 不能自定义请求头，
 * 只能把访问令牌放进 URL（会进入网关与浏览器历史日志），因此这里自己解析 SSE 帧。
 * 服务端每 5 分钟断开一次、代理或网络中断时按指数退避自动重连。
 */

export type StreamState = 'connecting' | 'open' | 'reconnecting' | 'closed'

export interface StreamOptions {
  /** 覆盖 fetch 实现（测试用） */
  fetchImpl?: typeof fetch
  /** 接口前缀，默认 /api/v1 */
  baseUrl?: string
  /** 第 n 次重连的等待毫秒数，默认 1 秒起、上限 30 秒 */
  reconnectDelay?: (attempt: number) => number
  onStateChange?: (state: StreamState) => void
  onError?: (error: unknown) => void
  /** 错误消息中的推送名称，默认「实时推送」 */
  label?: string
}

export type NodeStreamOptions = StreamOptions
export type CollectTaskStreamOptions = StreamOptions

const DEFAULT_BASE_URL = '/api/v1'

function defaultReconnectDelay(attempt: number): number {
  return Math.min(1000 * 2 ** Math.max(0, attempt - 1), 30000)
}

function currentToken(): string {
  try {
    return useSession().token
  } catch {
    return ''
  }
}

function isAbort(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError'
}

/** 解析单个 SSE 帧：忽略注释行，拼接 data 行后回调 */
export function handleFrame<T = unknown>(frame: string, onItems: (items: T[]) => void): void {
  const data: string[] = []
  for (const raw of frame.split('\n')) {
    const line = raw.trimEnd()
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
  }
  if (!data.length) return
  try {
    const parsed: unknown = JSON.parse(data.join('\n'))
    if (Array.isArray(parsed)) onItems(parsed as T[])
  } catch {
    // 帧不完整或格式异常时忽略，等待下一帧
  }
}

function subscribeStream<T>(
  path: string,
  onItems: (items: T[]) => void,
  options: StreamOptions = {}
): () => void {
  const doFetch: typeof fetch = options.fetchImpl ?? ((input, init) => fetch(input, init))
  const baseUrl = options.baseUrl ?? DEFAULT_BASE_URL
  const reconnectDelay = options.reconnectDelay ?? defaultReconnectDelay
  const label = options.label ?? '实时推送'

  let closed = false
  let attempt = 0
  let controller: AbortController | null = null
  let timer: ReturnType<typeof setTimeout> | null = null

  function setState(state: StreamState) {
    options.onStateChange?.(state)
  }

  function reconnect(immediate = false) {
    if (closed) return
    attempt += 1
    setState('reconnecting')
    timer = setTimeout(() => void connect(), immediate ? 0 : reconnectDelay(attempt))
  }

  async function readAll(body: ReadableStream<Uint8Array>): Promise<void> {
    const reader = body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    for (;;) {
      const { done, value } = await reader.read()
      if (done) return
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
      let index = buffer.indexOf('\n\n')
      while (index >= 0) {
        handleFrame<T>(buffer.slice(0, index), onItems)
        buffer = buffer.slice(index + 2)
        index = buffer.indexOf('\n\n')
      }
    }
  }

  async function connect(): Promise<void> {
    if (closed) return
    controller = new AbortController()
    setState(attempt === 0 ? 'connecting' : 'reconnecting')
    try {
      const token = currentToken()
      const response = await doFetch(`${baseUrl}${path}`, {
        headers: {
          // 同时声明 application/json：服务端在业务错误（40301、40401 等）时返回 JSON 错误体
          Accept: 'text/event-stream, application/json',
          ...(token ? { Authorization: `Bearer ${token}` } : {})
        },
        signal: controller.signal
      })
      if (response.status === 401) {
        // 访问令牌过期：刷新成功则立即重连，失败则交给请求层的登录跳转处理，不再重试
        if (await refreshAccessToken()) {
          reconnect(true)
          return
        }
        setState('closed')
        options.onError?.(new Error('登录已过期'))
        return
      }
      if (!response.ok || !response.body) {
        throw new Error(`${label}连接失败（${response.status}）`)
      }
      attempt = 0
      setState('open')
      await readAll(response.body)
      // 服务端 5 分钟超时或中间代理断开：重连
      reconnect()
    } catch (error) {
      if (closed || isAbort(error)) return
      options.onError?.(error)
      reconnect()
    }
  }

  void connect()

  return () => {
    closed = true
    if (timer) clearTimeout(timer)
    controller?.abort()
    setState('closed')
  }
}

/** 订阅指定项目的节点状态；返回取消订阅函数 */
export function subscribeNodeStream(
  projectId: string,
  onNodes: (nodes: NodeInfo[]) => void,
  options: NodeStreamOptions = {}
): () => void {
  return subscribeStream<NodeInfo>(
    `/stream/nodes?projectId=${encodeURIComponent(projectId)}`,
    onNodes,
    { ...options, label: options.label ?? '节点状态推送' }
  )
}

/** 订阅指定项目的采集任务进度（T2-07）；返回取消订阅函数 */
export function subscribeCollectTaskStream(
  projectId: string,
  onTasks: (tasks: CollectTask[]) => void,
  options: CollectTaskStreamOptions = {}
): () => void {
  return subscribeStream<CollectTask>(
    `/stream/projects/${encodeURIComponent(projectId)}/collect-tasks`,
    onTasks,
    { ...options, label: options.label ?? '采集任务推送' }
  )
}
