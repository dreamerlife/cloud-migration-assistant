import axios, {
  AxiosError,
  type AxiosRequestConfig,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { ElMessage } from 'element-plus/es/components/message/index'
import { useSession } from '@/stores/session'
import type { TokenResponse } from './auth'
import {
  ApiError,
  CANCELED_ERROR_CODE,
  ErrorCodes,
  NETWORK_ERROR_CODE,
  TIMEOUT_ERROR_CODE,
  isApiError,
  parseFieldErrors
} from './error'

declare module 'axios' {
  export interface AxiosRequestConfig {
    /** 不弹出错误提示（表单自行展示字段错误时使用） */
    skipErrorMessage?: boolean
    /** 取消同方法、同 URL、同参数的进行中请求，默认 true */
    cancelDuplicate?: boolean
    /** 40101 时不清理会话、不跳转登录（刷新令牌等内部请求使用） */
    skipAuthHandling?: boolean
    /** 已因令牌过期重试过一次，避免刷新失败时循环重试 */
    retried?: boolean
  }
}

interface Envelope<T = unknown> {
  code: number
  message: string
  data: T
}

function isEnvelope(value: unknown): value is Envelope {
  if (typeof value !== 'object' || value === null) return false
  const rec = value as Record<string, unknown>
  return typeof rec.code === 'number' && typeof rec.message === 'string' && 'data' in rec
}

const STATUS_MESSAGE: Record<number, string> = {
  400: '请求参数有误',
  401: '未登录或登录已过期',
  403: '当前角色无此权限',
  404: '资源不存在',
  500: '服务内部错误'
}

function statusMessage(status?: number): string {
  if (status === undefined) return '网络异常，请检查网络连接'
  return STATUS_MESSAGE[status] ?? `请求失败（${status}）`
}

const TIMEOUT_MESSAGE = '请求超时，请稍后重试'
const CANCELED_MESSAGE = '请求已取消'

export function toApiError(error: unknown): ApiError {
  if (isApiError(error)) return error
  if (axios.isAxiosError(error)) {
    const axiosError = error as AxiosError<unknown>
    if (axiosError.code === AxiosError.ECONNABORTED || axiosError.code === AxiosError.ETIMEDOUT) {
      return new ApiError({ code: TIMEOUT_ERROR_CODE, message: TIMEOUT_MESSAGE })
    }
    if (axiosError.code === AxiosError.ERR_CANCELED || axios.isCancel(error)) {
      return new ApiError({ code: CANCELED_ERROR_CODE, message: CANCELED_MESSAGE })
    }
    const res = axiosError.response
    if (!res) return new ApiError({ code: NETWORK_ERROR_CODE, message: '网络异常，请检查网络连接' })
    const body = res.data
    if (isEnvelope(body)) {
      return new ApiError({
        code: body.code,
        message: body.message || statusMessage(res.status),
        status: res.status,
        data: body.data,
        fieldErrors: body.code === ErrorCodes.BAD_REQUEST ? parseFieldErrors(body.data) : []
      })
    }
    return new ApiError({
      code: res.status,
      message: statusMessage(res.status),
      status: res.status,
      data: res.data
    })
  }
  return new ApiError({
    code: NETWORK_ERROR_CODE,
    message: error instanceof Error && error.message ? error.message : '请求失败'
  })
}

type UnauthorizedHandler = () => void

function defaultUnauthorizedHandler() {
  if (typeof window !== 'undefined') window.location.assign('/login')
}

let unauthorizedHandler: UnauthorizedHandler = defaultUnauthorizedHandler

/** 应用启动时注入路由跳转；默认跳转 /login（整页跳转） */
export function setUnauthorizedHandler(handler: UnauthorizedHandler) {
  unauthorizedHandler = handler
}

export function resetUnauthorizedHandler() {
  unauthorizedHandler = defaultUnauthorizedHandler
}

const service = axios.create({ baseURL: '/api/v1', timeout: 20000 })

const pending = new Map<string, AbortController>()
const signalOwners = new WeakMap<object, { key: string; controller: AbortController }>()

function stableStringify(value: unknown): string {
  if (value === undefined) return ''
  if (value === null || typeof value !== 'object') return JSON.stringify(value)
  if (typeof FormData !== 'undefined' && value instanceof FormData) return '[formdata]'
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(',')}]`
  const rec = value as Record<string, unknown>
  return `{${Object.keys(rec)
    .sort()
    .map((k) => `${JSON.stringify(k)}:${stableStringify(rec[k])}`)
    .join(',')}}`
}

function requestKey(config: InternalAxiosRequestConfig): string {
  const method = (config.method ?? 'get').toLowerCase()
  let tail = ''
  try {
    tail = `${stableStringify(config.params)} ${stableStringify(config.data)}`
  } catch {
    tail = ''
  }
  return `${method} ${config.url ?? ''} ${tail}`
}

function release(config?: InternalAxiosRequestConfig) {
  const signal = config?.signal as object | undefined
  const owner = signal ? signalOwners.get(signal) : undefined
  if (!owner || !signal) return
  signalOwners.delete(signal)
  if (pending.get(owner.key) === owner.controller) pending.delete(owner.key)
}

service.interceptors.request.use((config) => {
  try {
    const token = useSession().token
    if (token) config.headers.set('Authorization', `Bearer ${token}`)
  } catch {
    // Pinia 尚未激活（如模块初始化阶段）时不附加令牌
  }

  if (config.cancelDuplicate !== false) {
    const key = requestKey(config)
    pending.get(key)?.abort()
    const controller = new AbortController()
    const external = config.signal
    if (external) {
      if (external.aborted) controller.abort()
      else external.addEventListener?.('abort', () => controller.abort(), { once: true })
    }
    config.signal = controller.signal
    pending.set(key, controller)
    signalOwners.set(controller.signal, { key, controller })
  }
  return config
})

function toast(error: ApiError, config?: AxiosRequestConfig) {
  if (config?.skipErrorMessage || error.code === CANCELED_ERROR_CODE) return
  ElMessage.error(error.message)
}

function handleFailure(error: ApiError, config?: AxiosRequestConfig): ApiError {
  toast(error, config)
  if (error.code === ErrorCodes.UNAUTHORIZED && !config?.skipAuthHandling) {
    try {
      useSession().clear()
    } catch {
      // Pinia 尚未激活时仅执行跳转
    }
    unauthorizedHandler()
  }
  return error
}

function safeSession() {
  try {
    return useSession()
  } catch {
    return null
  }
}

type RefreshRequest = (refreshToken: string) => Promise<TokenResponse>

const defaultRefreshRequest: RefreshRequest = (refreshToken) =>
  // 响应拦截器已解包 data，类型上按 TokenResponse 断言
  service.post('/auth/refresh', { refreshToken }, {
    skipErrorMessage: true,
    skipAuthHandling: true,
    cancelDuplicate: false
  }) as unknown as Promise<TokenResponse>

let refreshRequest: RefreshRequest = defaultRefreshRequest

/** 测试可注入刷新请求；传 null 恢复默认 */
export function setRefreshRequest(fn: RefreshRequest | null) {
  refreshRequest = fn ?? defaultRefreshRequest
}

export function resetRefreshRequest() {
  refreshRequest = defaultRefreshRequest
}

let refreshing: Promise<boolean> | null = null

/** 访问令牌过期时用刷新令牌换新令牌；并发请求共用同一次刷新。SSE 等长连接在重连前也调用它 */
export function refreshAccessToken(): Promise<boolean> {
  if (!refreshing) {
    const refreshToken = safeSession()?.refreshToken ?? ''
    refreshing = (refreshToken ? refreshRequest(refreshToken) : Promise.reject(new Error('缺少刷新令牌')))
      .then((result) => {
        if (!result?.accessToken) return false
        safeSession()?.applyTokens(result)
        return true
      })
      .catch(() => false)
      .finally(() => {
        refreshing = null
      })
  }
  return refreshing
}

function isAuthUrl(url?: string): boolean {
  return (url ?? '').startsWith('/auth/')
}

async function readBlobText(blob: Blob): Promise<string> {
  if (typeof blob.text === 'function') return blob.text()
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result ?? ''))
    reader.onerror = () => reject(reader.error)
    reader.readAsText(blob)
  })
}

/** 文本/Blob 请求失败时，后端仍返回 JSON 统一错误信封；尝试解析以免丢失业务错误码（如 40302/40303） */
async function normalizeErrorResponse(error: unknown): Promise<void> {
  if (!axios.isAxiosError(error) || !error.response) return
  const responseType = error.config?.responseType
  if (responseType !== 'text' && responseType !== 'blob') return
  const body: unknown = error.response.data
  let text: string | null = null
  if (typeof body === 'string') {
    text = body
  } else if (typeof Blob !== 'undefined' && body instanceof Blob) {
    try {
      text = await readBlobText(body)
    } catch {
      return
    }
  }
  if (!text) return
  try {
    const parsed: unknown = JSON.parse(text)
    if (isEnvelope(parsed)) error.response.data = parsed
  } catch {
    // 非 JSON 错误体保持原样，由 toApiError 按 HTTP 状态提示
  }
}

function onResponse(response: AxiosResponse): unknown {
  const config = response.config
  release(config)
  const body: unknown = response.data
  if (!isEnvelope(body)) return body
  if (body.code !== ErrorCodes.OK) {
    const error = new ApiError({
      code: body.code,
      message: body.message || '请求失败',
      status: response.status,
      data: body.data,
      fieldErrors: body.code === ErrorCodes.BAD_REQUEST ? parseFieldErrors(body.data) : []
    })
    return Promise.reject(handleFailure(error, config))
  }
  return body.data
}

service.interceptors.response.use(
  onResponse as unknown as (value: AxiosResponse) => AxiosResponse,
  async (error: unknown) => {
    const config = axios.isAxiosError(error) ? error.config : undefined
    release(config)
    await normalizeErrorResponse(error)
    const apiError = toApiError(error)
    const canRetry =
      apiError.code === ErrorCodes.UNAUTHORIZED &&
      !!config &&
      !config.retried &&
      !config.skipAuthHandling &&
      !isAuthUrl(config.url)
    if (canRetry && (await refreshAccessToken())) {
      config!.retried = true
      return service.request(config!)
    }
    return Promise.reject(handleFailure(apiError, config))
  }
)

export interface HttpClient {
  request<T = unknown>(config: AxiosRequestConfig): Promise<T>
  get<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T>
  delete<T = unknown>(url: string, config?: AxiosRequestConfig): Promise<T>
  post<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T>
  put<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T>
  patch<T = unknown>(url: string, data?: unknown, config?: AxiosRequestConfig): Promise<T>
}

/** 已统一解包 data、按错误码提示并处理 40101 的请求客户端 */
export const http: HttpClient = {
  request: <T>(config: AxiosRequestConfig) => service.request<unknown, T>(config) as unknown as Promise<T>,
  get: <T>(url: string, config?: AxiosRequestConfig) =>
    service.request<unknown, T>({ ...config, method: 'GET', url }) as unknown as Promise<T>,
  delete: <T>(url: string, config?: AxiosRequestConfig) =>
    service.request<unknown, T>({ ...config, method: 'DELETE', url }) as unknown as Promise<T>,
  post: <T>(url: string, data?: unknown, config?: AxiosRequestConfig) =>
    service.request<unknown, T>({ ...config, method: 'POST', url, data }) as unknown as Promise<T>,
  put: <T>(url: string, data?: unknown, config?: AxiosRequestConfig) =>
    service.request<unknown, T>({ ...config, method: 'PUT', url, data }) as unknown as Promise<T>,
  patch: <T>(url: string, data?: unknown, config?: AxiosRequestConfig) =>
    service.request<unknown, T>({ ...config, method: 'PATCH', url, data }) as unknown as Promise<T>
}

export function request<T = unknown>(config: AxiosRequestConfig): Promise<T> {
  return http.request<T>(config)
}
