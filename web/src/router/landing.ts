import type { AdminLevel } from '@/types/role'

/** 登录/激活后的默认落地页：平台管理员 → 租户管理；租户管理员 → 工作台或项目列表；普通账号 → 项目/工作台 */
export function landingPath(adminLevel?: AdminLevel | null, canEnterWorkbench = false): string {
  if (adminLevel === 'PLATFORM_ADMIN') return '/platform/tenants'
  if (adminLevel === 'TENANT_ADMIN' && !canEnterWorkbench) return '/projects'
  return '/'
}

export function loginTarget(redirect: unknown, adminLevel?: AdminLevel | null, canEnterWorkbench = false): string {
  if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//') &&
      !redirect.startsWith('/login') && redirect !== '/') return redirect
  return landingPath(adminLevel, canEnterWorkbench)
}
