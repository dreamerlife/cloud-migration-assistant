import { http } from './http'
import type { components } from './generated/schema'

export type AuditEntry = components['schemas']['AuditLogRecord']
export type AuditFilters = { action?: string; from?: string; to?: string }

export const auditApi = {
  platform: (params: AuditFilters & { page: number; size: number }) =>
    http.get<components['schemas']['PageResultAuditLogRecord']>('/platform/audit-logs', { params }),
  tenant: (params: AuditFilters & { page: number; size: number }) =>
    http.get<components['schemas']['PageResultAuditLogRecord']>('/tenant/audit-logs', { params }),
  list: (projectId: string, params: AuditFilters & { page: number; size: number }) =>
    http.get<components['schemas']['PageResultAuditLogRecord']>(`/projects/${projectId}/audit-logs`, { params }),
  exportCsv: (projectId: string, params: AuditFilters) =>
    http.get<Blob>(`/projects/${projectId}/audit-logs/export`, { params, responseType: 'blob' })
}
