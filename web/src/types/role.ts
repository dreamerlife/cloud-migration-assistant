// PRD 2.1，权限码与后端 com.cma.common.Permission 一致
export type Role = 'ENGINEER' | 'ARCHITECT' | 'PM' | 'CUSTOMER'
/** 账号级管理身份（与项目角色正交） */
export type AdminLevel = 'PLATFORM_ADMIN' | 'TENANT_ADMIN'
export type Perm = 'TASK' | 'MIGRATION' | 'VIEW' | 'ADJUST' | 'FREEZE' | 'SURVEY' | 'MEMBER' | 'WORKBENCH'

export const ROLES: Role[] = ['ENGINEER', 'ARCHITECT', 'PM', 'CUSTOMER']

export function roleNames(roles: Role[]): string {
  return roles.map(role => ROLE_NAME[role]).join('、')
}

export const PERMS: Record<Perm, Role[]> = {
  TASK: ['ENGINEER'],
  MIGRATION: ['ENGINEER'],
  VIEW: ['ENGINEER', 'ARCHITECT', 'PM', 'CUSTOMER'],
  ADJUST: ['ARCHITECT'],
  FREEZE: ['ARCHITECT', 'PM'],
  SURVEY: ['ENGINEER', 'ARCHITECT', 'PM', 'CUSTOMER'],
  MEMBER: ['PM'],
  WORKBENCH: ['ENGINEER', 'ARCHITECT', 'PM']
}

/** 只读权限码：归档项目下仍可用（后端归档守卫只拦截写方法，PRD PJ-02） */
export const READ_PERMS: Perm[] = ['VIEW', 'WORKBENCH']

export const PERM_ORDER: Perm[] = ['TASK', 'MIGRATION', 'VIEW', 'ADJUST', 'FREEZE', 'SURVEY', 'MEMBER', 'WORKBENCH']

export const ROLE_NAME: Record<Role, string> = { ENGINEER: '交付工程师', ARCHITECT: '迁移架构师', PM: '项目经理', CUSTOMER: '客户' }

/** 权限矩阵展示用：权限码 → PRD 2.1 权限表中的操作名称 */
export const PERM_NAME: Record<Perm, string> = {
  TASK: '管理采集任务与凭据、导入资产清单',
  MIGRATION: '创建与执行数据迁移任务',
  VIEW: '查看资源清单、依赖、评估结果',
  ADJUST: '调整策略、规格、应用归属、波次',
  FREEZE: '评估定版、生成报告',
  SURVEY: '填写问卷、确认待决事项',
  MEMBER: '管理项目与成员',
  WORKBENCH: '查看工作台、采集任务、数据迁移任务'
}

/** 目标云（PJ-01），编码与后端 com.cma.project.domain.Cloud 一致 */
export const CLOUDS: { code: string; label: string }[] = [
  { code: 'aliyun', label: '阿里云' },
  { code: 'huawei', label: '华为云' },
  { code: 'tencent', label: '腾讯云' },
  { code: 'ctyun', label: '天翼云' }
]

export const CLOUD_NAME: Record<string, string> = Object.fromEntries(CLOUDS.map((c) => [c.code, c.label]))
