import { beforeEach, describe, expect, it } from 'vitest'
import { createApp, nextTick } from 'vue'
import { setActivePinia } from 'pinia'
import { createCmaPinia } from './pinia'
import { useSession } from './session'
import { PERMS, READ_PERMS, type Perm } from '@/types/role'
import { makeProject, makeTokens, makeUser } from '@/test/factories'

function freshPinia() {
  const pinia = createCmaPinia()
  createApp({}).use(pinia)
  setActivePinia(pinia)
}

function persisted(): Record<string, string> {
  const raw = localStorage.getItem('cma.session')
  return raw ? (JSON.parse(raw) as Record<string, string>) : {}
}

describe('session store', () => {
  beforeEach(() => {
    freshPinia()
  })

  it('令牌经持久化插件写入 localStorage 并可在新实例中恢复', async () => {
    const session = useSession()
    expect(session.isAuthenticated).toBe(false)
    session.setToken('jwt-abc')
    expect(session.isAuthenticated).toBe(true)
    await nextTick()
    expect(persisted().token).toBe('jwt-abc')

    freshPinia()
    expect(useSession().token).toBe('jwt-abc')
    expect(useSession().isAuthenticated).toBe(true)
  })

  it('applyTokens 写入访问令牌、刷新令牌与账号', async () => {
    const session = useSession()
    session.applyTokens(makeTokens())
    expect(session.token).toBe('access-1')
    expect(session.refreshToken).toBe('refresh-1')
    expect(session.email).toBe('pm@example.com')
    expect(session.name).toBe('项目经理')
    await nextTick()
    expect(persisted().refreshToken).toBe('refresh-1')

    freshPinia()
    expect(useSession().refreshToken).toBe('refresh-1')
  })

  it('clear 清空状态与本地令牌', async () => {
    const session = useSession()
    session.applyTokens(makeTokens())
    session.setProjects([makeProject({ id: 'p1', roles: ['PM'], status: 'archived' })])
    session.hasFrozenVersion = true
    session.clear()
    expect(session.token).toBe('')
    expect(session.refreshToken).toBe('')
    expect(session.name).toBe('')
    expect(session.email).toBe('')
    expect(session.projectId).toBe('')
    expect(session.projects).toEqual([])
    expect(session.archived).toBe(false)
    expect(session.hasFrozenVersion).toBe(false)
    expect(session.adminLevel).toBeNull()
    expect(session.ready).toBe(true)
    await nextTick()
    expect(localStorage.getItem('cma.session')).toBeNull()
  })

  it('applyUser 写入管理身份并可判定平台/租户管理员', () => {
    const session = useSession()
    session.applyUser(makeUser({ adminLevel: 'PLATFORM_ADMIN' }))
    expect(session.adminLevel).toBe('PLATFORM_ADMIN')
    expect(session.isPlatformAdmin).toBe(true)
    expect(session.isTenantAdmin).toBe(false)
    session.applyUser(makeUser({ adminLevel: 'TENANT_ADMIN' }))
    expect(session.isTenantAdmin).toBe(true)
    session.applyUser(makeUser())
    expect(session.adminLevel).toBeNull()
  })

  it('角色权限映射与 PRD 2.1 / 后端 Permission 一致', () => {
    const expected: Record<Perm, string[]> = {
      TASK: ['ENGINEER'],
      MIGRATION: ['ENGINEER'],
      VIEW: ['ENGINEER', 'ARCHITECT', 'PM', 'CUSTOMER'],
      ADJUST: ['ARCHITECT'],
      FREEZE: ['ARCHITECT', 'PM'],
      SURVEY: ['ENGINEER', 'ARCHITECT', 'PM', 'CUSTOMER'],
      MEMBER: ['PM'],
      WORKBENCH: ['ENGINEER', 'ARCHITECT', 'PM']
    }
    expect(PERMS).toEqual(expected)
    expect(READ_PERMS).toEqual(['VIEW', 'WORKBENCH'])
  })

  it('七种服务方组合取权限并集，归档保持只读，跨项目不继承权限', () => {
    const session = useSession()
    const service = ['ENGINEER', 'ARCHITECT', 'PM'] as const
    for (let mask = 1; mask < 8; mask++) {
      const roles = service.filter((_, i) => mask & (1 << i))
      session.setRoles(roles)
      for (const perm of Object.keys(PERMS) as Perm[]) {
        expect(session.can(perm)).toBe(roles.some(role => PERMS[perm].includes(role)))
      }
    }
    session.setProjects([makeProject({ id: 'one', roles: [...service], status: 'archived' }),
      makeProject({ id: 'two', roles: ['CUSTOMER'] })])
    expect(session.can('MEMBER')).toBe(false)
    expect(session.roleCan('MEMBER')).toBe(true)
    session.selectProject('two')
    expect(session.can('VIEW')).toBe(false)
    expect(session.roleCan('MEMBER')).toBe(false)
    expect(session.can('TASK')).toBe(false)
  })

  it('未选择项目时没有任何权限', () => {
    const session = useSession()
    expect(session.can('VIEW')).toBe(false)
    expect(session.can('MEMBER')).toBe(false)
    expect(session.roleCan('VIEW')).toBe(false)
    expect(session.currentProject).toBeNull()
  })

  it('can 按角色判断，归档项目仅保留只读权限', () => {
    const session = useSession()
    session.setRoles(['PM'])
    expect(session.can('MEMBER')).toBe(true)
    expect(session.can('FREEZE')).toBe(true)
    expect(session.can('TASK')).toBe(false)

    session.$patch({ archived: true })
    expect(session.can('VIEW')).toBe(true)
    expect(session.can('WORKBENCH')).toBe(true)
    expect(session.can('FREEZE')).toBe(false)
    expect(session.can('MEMBER')).toBe(false)
    // 取消归档等归档后仍需可用的入口只看角色
    expect(session.roleCan('MEMBER')).toBe(true)
  })

  it('客户只能查看已定版结果', () => {
    const session = useSession()
    session.setRoles(['CUSTOMER'])
    expect(session.can('SURVEY')).toBe(true)
    expect(session.can('WORKBENCH')).toBe(false)
    expect(session.can('VIEW')).toBe(false)
    session.hasFrozenVersion = true
    expect(session.can('VIEW')).toBe(true)
  })

  it('setProjects 保留仍可访问的已选项目，否则选第一个', async () => {
    const session = useSession()
    session.setProjects([makeProject({ id: 'p1', roles: ['PM'] }), makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    expect(session.projectId).toBe('p1')
    expect(session.roles).toEqual(['PM'])
    await nextTick()
    expect(persisted().projectId).toBe('p1')

    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    expect(session.projectId).toBe('p2')
    expect(session.roles).toEqual(['ENGINEER'])

    session.setProjects([])
    expect(session.projectId).toBe('')
    expect(session.roles).toEqual([])
    await nextTick()
    expect(localStorage.getItem('cma.session')).toBeNull()
  })

  it('selectProject 只接受列表中的项目', () => {
    const session = useSession()
    session.setProjects([makeProject({ id: 'p1', roles: ['PM'] })])
    expect(session.selectProject('unknown')).toBe(false)
    expect(session.projectId).toBe('p1')
    expect(session.selectProject('p1')).toBe(true)
    expect(session.projectName).toBe('测试项目')
  })

  it('syncProject 同步列表与当前项目的归档状态', () => {
    const session = useSession()
    session.setProjects([makeProject({ id: 'p1', roles: ['PM'] })])
    expect(session.archived).toBe(false)

    session.syncProject(makeProject({ id: 'p1', roles: ['PM'], status: 'archived', archivedAt: '2026-12-16T00:00:00Z' }))
    expect(session.archived).toBe(true)
    expect(session.projects[0].status).toBe('archived')

    // 非当前项目只更新列表
    session.syncProject(makeProject({ id: 'p2', roles: ['ENGINEER'] }))
    expect(session.projects).toHaveLength(2)
    expect(session.projectId).toBe('p1')
    expect(session.roles).toEqual(['PM'])
  })
})
