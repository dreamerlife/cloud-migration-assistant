import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError, type AxiosAdapter, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import { createPinia, setActivePinia } from 'pinia'
import { ElMessage } from 'element-plus/es/components/message/index'
import { http, resetUnauthorizedHandler, setUnauthorizedHandler, toApiError } from './http'
import {
  ApiError,
  CANCELED_ERROR_CODE,
  ErrorCodes,
  NETWORK_ERROR_CODE,
  TIMEOUT_ERROR_CODE,
  extractFieldErrors,
  parseFieldErrors
} from './error'
import { useSession } from '@/stores/session'

vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: { error: vi.fn() } }))

const toastError = vi.mocked(ElMessage.error)

function envelope(code: number, data: unknown, message = 'ok') {
  return { code, message, data }
}

function responseOf(config: InternalAxiosRequestConfig, data: unknown, status = 200): AxiosResponse {
  return { data, status, statusText: '', headers: {}, config }
}

function jsonAdapter(data: unknown, status = 200): AxiosAdapter {
  return async (config) => {
    const response = responseOf(config, data, status)
    if (status >= 200 && status < 300) return response
    throw new AxiosError('Request failed', AxiosError.ERR_BAD_REQUEST, config, undefined, response)
  }
}

function errorAdapter(error: AxiosError): AxiosAdapter {
  return async () => {
    throw error
  }
}

function networkError(config: InternalAxiosRequestConfig, code: string) {
  return new AxiosError('failed', code, config)
}

describe('http 请求封装', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    toastError.mockClear()
    resetUnauthorizedHandler()
  })

  afterEach(() => {
    resetUnauthorizedHandler()
  })

  it('成功时解包 data 并携带令牌', async () => {
    const session = useSession()
    session.setToken('token-1')
    let auth: string | undefined
    const adapter: AxiosAdapter = async (config) => {
      auth = String(config.headers.get('Authorization'))
      return responseOf(config, envelope(0, { id: 7 }))
    }
    const data = await http.get<{ id: number }>('/projects/7', { adapter })
    expect(data).toEqual({ id: 7 })
    expect(auth).toBe('Bearer token-1')
    expect(toastError).not.toHaveBeenCalled()
  })

  it('非统一返回结构时原样返回', async () => {
    const adapter = jsonAdapter('plain-text')
    await expect(http.get<string>('/export', { adapter })).resolves.toBe('plain-text')
  })

  it('40001 返回字段错误并可提取为表单错误映射', async () => {
    const adapter = jsonAdapter(
      envelope(ErrorCodes.BAD_REQUEST, [{ field: 'size', message: '最大为 100' }], '参数校验失败'),
      400
    )
    const error = (await http.get('/hosts?size=101', { adapter, skipErrorMessage: true }).catch((e) => e)) as ApiError
    expect(error).toBeInstanceOf(ApiError)
    expect(error.code).toBe(ErrorCodes.BAD_REQUEST)
    expect(error.status).toBe(400)
    expect(error.message).toBe('参数校验失败')
    expect(error.fieldErrors).toEqual([{ field: 'size', message: '最大为 100' }])
    expect(extractFieldErrors(error)).toEqual({ size: '最大为 100' })
    expect(toastError).not.toHaveBeenCalled()
  })

  it('HTTP 200 但业务码非 0 时按错误处理', async () => {
    const adapter = jsonAdapter(envelope(40302, null, '项目已归档，数据只读'))
    await expect(http.post('/projects/1/hosts', {}, { adapter })).rejects.toMatchObject({
      code: 40302,
      message: '项目已归档，数据只读'
    })
    expect(toastError).toHaveBeenCalledWith('项目已归档，数据只读')
  })

  it('40101 清理令牌并跳转登录', async () => {
    const session = useSession()
    session.setToken('expired')
    const onUnauthorized = vi.fn()
    setUnauthorizedHandler(onUnauthorized)
    const adapter = jsonAdapter(envelope(ErrorCodes.UNAUTHORIZED, null, '未登录或登录已过期'), 401)
    const error = (await http.get('/projects', { adapter }).catch((e) => e)) as ApiError
    expect(error.code).toBe(ErrorCodes.UNAUTHORIZED)
    expect(session.token).toBe('')
    expect(session.isAuthenticated).toBe(false)
    expect(onUnauthorized).toHaveBeenCalledTimes(1)
    expect(toastError).toHaveBeenCalledWith('未登录或登录已过期')
  })

  it('网络异常与超时给出可展示提示', async () => {
    const networkAdapter: AxiosAdapter = async (config) => {
      throw networkError(config, AxiosError.ERR_NETWORK)
    }
    await expect(http.get('/projects', { adapter: networkAdapter })).rejects.toMatchObject({
      code: NETWORK_ERROR_CODE,
      message: '网络异常，请检查网络连接'
    })
    expect(toastError).toHaveBeenLastCalledWith('网络异常，请检查网络连接')

    const timeoutAdapter: AxiosAdapter = async (config) => {
      throw networkError(config, AxiosError.ECONNABORTED)
    }
    await expect(http.get('/projects', { adapter: timeoutAdapter })).rejects.toMatchObject({
      code: TIMEOUT_ERROR_CODE,
      message: '请求超时，请稍后重试'
    })
    expect(toastError).toHaveBeenLastCalledWith('请求超时，请稍后重试')
  })

  it('非统一结构的 HTTP 错误按状态码提示', async () => {
    const adapter = jsonAdapter('<html>bad gateway</html>', 502)
    await expect(http.get('/projects', { adapter })).rejects.toMatchObject({
      code: 502,
      status: 502,
      message: '请求失败（502）'
    })
  })

  it('取消重复请求：同参请求只保留后发的一个', async () => {
    let calls = 0
    const adapter: AxiosAdapter = (config) => {
      calls += 1
      if (calls === 1) {
        return new Promise((_, reject) => {
          config.signal?.addEventListener?.('abort', () => {
            reject(new AxiosError('canceled', AxiosError.ERR_CANCELED, config))
          })
        })
      }
      return Promise.resolve(responseOf(config, envelope(0, 'second')))
    }
    const first = http.get<string>('/projects', { adapter, params: { page: 1 } })
    await new Promise((resolve) => setTimeout(resolve, 0))
    const second = await http.get<string>('/projects', { adapter, params: { page: 1 } })
    expect(second).toBe('second')
    await expect(first).rejects.toMatchObject({ code: CANCELED_ERROR_CODE })
    expect(toastError).not.toHaveBeenCalled()
  })

  it('cancelDuplicate=false 时不取消同参请求', async () => {
    const adapter = jsonAdapter(envelope(0, 'ok'))
    await expect(
      Promise.all([
        http.get('/projects', { adapter, cancelDuplicate: false }),
        http.get('/projects', { adapter, cancelDuplicate: false })
      ])
    ).resolves.toEqual(['ok', 'ok'])
  })

  it('支持外部 AbortController 取消请求', async () => {
    const adapter: AxiosAdapter = (config) => {
      return new Promise((_, reject) => {
        config.signal?.addEventListener?.('abort', () => {
          reject(new AxiosError('canceled', AxiosError.ERR_CANCELED, config))
        })
      })
    }
    const controller = new AbortController()
    const pending = http.get('/projects', { adapter, signal: controller.signal })
    await new Promise((resolve) => setTimeout(resolve, 0))
    controller.abort()
    await expect(pending).rejects.toMatchObject({ code: CANCELED_ERROR_CODE })
    expect(toastError).not.toHaveBeenCalled()
  })

  it('toApiError 处理已取消的 axios 错误与未知错误', () => {
    expect(toApiError(new AxiosError('canceled', AxiosError.ERR_CANCELED)).code).toBe(CANCELED_ERROR_CODE)
    expect(toApiError(new Error('boom')).message).toBe('boom')
    expect(toApiError('weird').message).toBe('请求失败')
    const already = new ApiError({ code: 1, message: 'x' })
    expect(toApiError(already)).toBe(already)
  })

  it('parseFieldErrors 忽略无效项', () => {
    expect(parseFieldErrors(null)).toEqual([])
    expect(parseFieldErrors([{ field: 'a', message: 'x' }, { field: 1 }, null])).toEqual([{ field: 'a', message: 'x' }])
  })

  it('post/put/patch/delete 包装方法与错误适配', async () => {
    const adapter = jsonAdapter(envelope(0, 'done'))
    let method = ''
    const capture: AxiosAdapter = async (config) => {
      method = config.method ?? ''
      return adapter(config)
    }
    await expect(http.post('/a', { x: 1 }, { adapter: capture })).resolves.toBe('done')
    expect(method).toBe('post')
    await expect(http.put('/a', { x: 1 }, { adapter: capture })).resolves.toBe('done')
    expect(method).toBe('put')
    await expect(http.patch('/a', { x: 1 }, { adapter: capture })).resolves.toBe('done')
    expect(method).toBe('patch')
    await expect(http.delete('/a', { adapter: capture })).resolves.toBe('done')
    expect(method).toBe('delete')
    const failing = errorAdapter(new AxiosError('x', AxiosError.ERR_BAD_RESPONSE))
    await expect(http.request({ url: '/a', adapter: failing })).rejects.toBeInstanceOf(ApiError)
  })
})
