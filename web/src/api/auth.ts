import { http } from './http'
import type { AdminLevel } from '@/types/role'

/** 账号信息（/auth/me、登录与刷新返回） */
export interface AuthUser {
  id: string
  tenantId: string
  email: string
  name: string
  /** 账号级管理身份；普通账号为 null */
  adminLevel: AdminLevel | null
  customerAccount: boolean
}

export interface TokenResponse {
  accessToken: string
  refreshToken: string
  expiresIn: number
  user: AuthUser
}

export interface LoginPayload {
  email: string
  password: string
  /** 邮箱存在于多个租户时必须指定 */
  tenantId?: string
}

/** 认证接口（T1-01、T1-05）。表单自行展示错误，因此统一不弹全局提示 */
export const authApi = {
  login: (payload: LoginPayload) =>
    http.post<TokenResponse>('/auth/login', payload, { skipErrorMessage: true }),
  refresh: (refreshToken: string) =>
    http.post<TokenResponse>('/auth/refresh', { refreshToken }, { skipErrorMessage: true }),
  logout: (refreshToken: string) =>
    http.post<void>('/auth/logout', { refreshToken }, { skipErrorMessage: true }),
  me: () => http.get<AuthUser>('/auth/me', { skipErrorMessage: true }),
  acceptInvitation: (token: string, password: string) =>
    http.post<TokenResponse>(`/auth/invitations/${encodeURIComponent(token)}/accept`, { password }, { skipErrorMessage: true })
}
