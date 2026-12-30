import type { Member, Project } from '@/api/projects'
import type { AuthUser, TokenResponse } from '@/api/auth'
import type { Role } from '@/types/role'

/** 测试用项目；默认角色为项目经理 */
export function makeProject(overrides: Partial<Project> = {}): Project {
  return {
    id: 'p1',
    name: '测试项目',
    customer: '测试客户',
    clouds: ['aliyun'],
    startDate: '2026-01-01',
    endDate: '2026-12-31',
    status: 'active',
    retentionDays: 180,
    archivedAt: null,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
    roles: ['PM'] as Role[],
    ...overrides
  }
}

export function makeMember(overrides: Partial<Member> = {}): Member {
  return {
    userId: 'u1',
    email: 'member@example.com',
    name: '成员',
    roles: ['ENGINEER'] as Role[],
    activated: true,
    serviceEligible: true,
    ...overrides
  }
}

export function makeUser(overrides: Partial<AuthUser> = {}): AuthUser {
  return { id: 'u1', tenantId: 't1', email: 'pm@example.com', name: '项目经理', adminLevel: null, customerAccount: false, ...overrides }
}

export function makeTokens(overrides: Partial<TokenResponse> = {}): TokenResponse {
  return { accessToken: 'access-1', refreshToken: 'refresh-1', expiresIn: 900, user: makeUser(), ...overrides }
}
