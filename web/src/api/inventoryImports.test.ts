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

import { inventoryImportApi } from './inventoryImports'

describe('资产清单导入接口', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    http.get.mockResolvedValue(new Blob())
    http.post.mockResolvedValue({ id: 'imp-1' })
  })

  it('下载模板返回二进制', async () => {
    await inventoryImportApi.downloadTemplate()
    expect(http.get).toHaveBeenCalledWith('/templates/inventory', { responseType: 'blob' })
  })

  it('上传文件使用 multipart 字段 file', async () => {
    const file = new File(['ip,hostname'], 'inventory.csv', { type: 'text/csv' })
    await inventoryImportApi.upload('p1', file)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/inventory-imports', expect.any(FormData))
    const form = http.post.mock.calls[0][1] as FormData
    expect(form.get('file')).toBe(file)
  })

  it('确认合并提交逐条冲突决策', async () => {
    const decisions = [{ key: 'row-6', field: 'hostname', choice: 'import' }]
    await inventoryImportApi.apply('p1', 'imp-1', decisions)
    expect(http.post).toHaveBeenCalledWith('/projects/p1/inventory-imports/imp-1/apply', { decisions })
  })
})
