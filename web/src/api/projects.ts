import { http } from './http'
import type { Role } from '@/types/role'

export interface Project {
  id: string
  name: string
  customer: string
  clouds: string[]
  startDate: string
  endDate: string
  /** active | archived */
  status: string
  retentionDays: number
  archivedAt: string | null
  createdAt: string
  updatedAt: string
  /** 当前用户在该项目中的角色 */
  roles: Role[]
}

export interface ProjectPayload {
  name: string
  customer: string
  clouds: string[]
  startDate: string
  endDate: string
}

export interface Member {
  userId: string
  email: string
  name: string
  roles: Role[]
  /** 是否已设置密码（未激活的客户账号为 false） */
  activated: boolean
  serviceEligible: boolean
}

export interface InviteResult {
  member: Member
  /** 新建客户账号时的设置密码链接；账号邀请为空 */
  inviteUrl: string | null
  mailSent: boolean
}

/** 项目与成员接口（T1-04、T1-05） */
export const projectApi = {
  list: () => http.get<Project[]>('/projects'),
  create: (payload: ProjectPayload) => http.post<Project>('/projects', payload),
  detail: (projectId: string) => http.get<Project>(`/projects/${projectId}`),
  update: (projectId: string, payload: ProjectPayload) => http.put<Project>(`/projects/${projectId}`, payload),
  archive: (projectId: string) => http.post<Project>(`/projects/${projectId}/archive`),
  unarchive: (projectId: string) => http.post<Project>(`/projects/${projectId}/unarchive`),
  members: (projectId: string) => http.get<Member[]>(`/projects/${projectId}/members`),
  invite: (projectId: string, payload: { email: string; roles: Role[] }) =>
    http.post<InviteResult>(`/projects/${projectId}/members`, payload),
  updateRoles: (projectId: string, userId: string, roles: Role[]) =>
    http.put<Member>(`/projects/${projectId}/members/${userId}`, { roles }),
  removeMember: (projectId: string, userId: string) =>
    http.delete<void>(`/projects/${projectId}/members/${userId}`)
}
