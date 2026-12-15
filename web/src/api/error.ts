export interface FieldViolation {
  field: string
  message: string
}

export const ErrorCodes = {
  OK: 0,
  BAD_REQUEST: 40001,
  UNAUTHORIZED: 40101,
  ACCOUNT_LOCKED: 40102,
  FORBIDDEN: 40301,
  INTERNAL_ERROR: 50001
} as const

/** 非后端业务码：请求未到达服务端或未完成 */
export const NETWORK_ERROR_CODE = -1
export const TIMEOUT_ERROR_CODE = -2
export const CANCELED_ERROR_CODE = -3

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError
}

/** 后端 40001 的 data：[{ field, message }] */
export function parseFieldErrors(data: unknown): FieldViolation[] {
  if (!Array.isArray(data)) return []
  const list: FieldViolation[] = []
  for (const item of data) {
    if (item && typeof item === 'object') {
      const rec = item as Record<string, unknown>
      if (typeof rec.field === 'string' && typeof rec.message === 'string') {
        list.push({ field: rec.field, message: rec.message })
      }
    }
  }
  return list
}

export class ApiError extends Error {
  readonly code: number
  readonly status?: number
  readonly data?: unknown
  readonly fieldErrors: FieldViolation[]

  constructor(options: {
    code: number
    message: string
    status?: number
    data?: unknown
    fieldErrors?: FieldViolation[]
  }) {
    super(options.message)
    this.name = 'ApiError'
    this.code = options.code
    this.status = options.status
    this.data = options.data
    this.fieldErrors = options.fieldErrors ?? []
  }

  /** 字段名 → 错误提示，便于绑定到表单字段 */
  get fields(): Record<string, string> {
    const result: Record<string, string> = {}
    for (const item of this.fieldErrors) {
      if (!(item.field in result)) result[item.field] = item.message
    }
    return result
  }
}

export function extractFieldErrors(error: unknown): Record<string, string> {
  return error instanceof ApiError ? error.fields : {}
}
