// PRD 2.1，权限码与后端 com.cma.common.Permission 一致
export type Role = 'ENGINEER' | 'ARCHITECT' | 'PM' | 'CUSTOMER'
export type Perm = 'TASK' | 'MIGRATION' | 'VIEW' | 'ADJUST' | 'FREEZE' | 'SURVEY' | 'MEMBER' | 'WORKBENCH'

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

export const ROLE_NAME: Record<Role, string> = { ENGINEER: '交付工程师', ARCHITECT: '迁移架构师', PM: '项目经理', CUSTOMER: '客户' }
