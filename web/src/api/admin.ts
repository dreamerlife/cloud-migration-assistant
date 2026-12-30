import { http } from './http'
import type { components } from './generated/schema'
import type { AdminLevel } from '@/types/role'

export interface AdminAccount {
  id: string
  tenantId: string
  email: string
  name: string
  adminLevel: AdminLevel | null
  activated: boolean
  customerAccount: boolean
  createdAt: string
}

export interface PlatformTenant {
  id: string
  name: string
  createdAt: string
  adminUserId: string | null
  adminName: string | null
  adminEmail: string | null
  adminActivated: boolean
}

export interface TenantCreated {
  tenantId: string
  tenantName: string
  createdAt: string
  admin: AdminAccount
  activationUrl: string
  mailSent: boolean
}

export interface AccountCreated {
  account: AdminAccount
  activationUrl: string
  mailSent: boolean
}

export interface ActivationResult {
  activationUrl: string
  mailSent: boolean
}

export interface CreateTenantPayload {
  name: string
  adminName: string
  adminEmail: string
}

export interface CreateAccountPayload {
  email: string
  name: string
}

/** 平台管理员接口：创建客户租户及首个租户管理员、查看客户租户、重发未激活租户管理员激活链接 */
export const platformAdminApi = {
  assignAdmin: (tenantId: string, payload: components['schemas']['AssignAdminRequest']) =>
    http.post<components['schemas']['ActivationResponse']>(`/platform/tenants/${encodeURIComponent(tenantId)}/admins`, payload),
  listTenants: () => http.get<PlatformTenant[]>('/platform/tenants'),
  createTenant: (payload: CreateTenantPayload) => http.post<TenantCreated>('/platform/tenants', payload),
  resendTenantAdminActivation: (tenantId: string, userId: string) =>
    http.post<ActivationResult>(`/platform/tenants/${encodeURIComponent(tenantId)}/admins/${encodeURIComponent(userId)}/resend-activation`)
}

/** 租户管理员接口：查看本租户账号、开通服务方账号、重发未激活账号激活链接 */
export const tenantAdminApi = {
  listAccounts: () => http.get<AdminAccount[]>('/tenant/accounts'),
  createAccount: (payload: CreateAccountPayload) => http.post<AccountCreated>('/tenant/accounts', payload),
  resendActivation: (userId: string) =>
    http.post<ActivationResult>(`/tenant/accounts/${encodeURIComponent(userId)}/resend-activation`)
}
