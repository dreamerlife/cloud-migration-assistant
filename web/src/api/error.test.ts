import { describe, expect, it } from 'vitest'
import { ApiError, ErrorCodes } from './error'

describe('ApiError', () => {
  it('保留错误码、状态、数据与字段错误', () => {
    const error = new ApiError({
      code: ErrorCodes.BAD_REQUEST,
      message: '参数校验失败',
      status: 400,
      data: [{ field: 'page', message: '最小为 1' }],
      fieldErrors: [
        { field: 'page', message: '最小为 1' },
        { field: 'page', message: '重复项' }
      ]
    })
    expect(error).toBeInstanceOf(Error)
    expect(error.name).toBe('ApiError')
    expect(error.status).toBe(400)
    expect(error.data).toEqual([{ field: 'page', message: '最小为 1' }])
    expect(error.fields).toEqual({ page: '最小为 1' })
  })

  it('没有字段错误时返回空映射', () => {
    const error = new ApiError({ code: 50001, message: '服务内部错误' })
    expect(error.fieldErrors).toEqual([])
    expect(error.fields).toEqual({})
  })
})
