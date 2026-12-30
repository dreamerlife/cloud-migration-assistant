import type { AdminLevel } from '@/types/role'

/** 登录/激活后的默认落地页：平台管理员 → 租户管理；租户管理员 → 账号管理；普通账号 → 项目/工作台 */
export function landingPath(adminLevel?: AdminLevel | null): string {
  if (adminLevel === 'PLATFORM_ADMIN') return '/platform/tenants'
  if (adminLevel === 'TENANT_ADMIN') return '/tenant/accounts'
  return '/'
}

export function loginTarget(redirect: unknown, adminLevel?: AdminLevel | null): string {
  if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//') &&
      !redirect.startsWith('/login') && redirect !== '/') return redirect
  return landingPath(adminLevel)
}
