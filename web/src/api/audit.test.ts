import { expect, it, vi } from 'vitest'
import { auditApi } from './audit'
import { http } from './http'

vi.mock('./http', () => ({ http: { get: vi.fn() } }))

it('按项目分页查询审计并下载 CSV', async () => {
  await auditApi.platform({ page: 1, size: 20 })
  expect(http.get).toHaveBeenCalledWith('/platform/audit-logs', { params: { page: 1, size: 20 } })
  await auditApi.tenant({ page: 1, size: 20 })
  expect(http.get).toHaveBeenCalledWith('/tenant/audit-logs', { params: { page: 1, size: 20 } })
  await auditApi.list('p1', { page: 2, size: 20 })
  expect(http.get).toHaveBeenCalledWith('/projects/p1/audit-logs', { params: { page: 2, size: 20 } })
  await auditApi.exportCsv('p1', { action: 'EXPORT' })
  expect(http.get).toHaveBeenCalledWith('/projects/p1/audit-logs/export', {
    params: { action: 'EXPORT' }, responseType: 'blob'
  })
})
