import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useSession } from './session'
import { PERMS, type Perm } from '@/types/role'

describe('session store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('令牌写入 localStorage 并可在新实例中恢复', () => {
    const session = useSession()
    expect(session.isAuthenticated).toBe(false)
    session.setToken('jwt-abc')
    expect(session.isAuthenticated).toBe(true)
    expect(localStorage.getItem('cma.token')).toBe('jwt-abc')

    setActivePinia(createPinia())
    expect(useSession().token).toBe('jwt-abc')
    expect(useSession().isAuthenticated).toBe(true)
  })

  it('clear 清空状态与本地令牌', () => {
    const session = useSession()
    session.setToken('jwt-abc')
    session.$patch({ name: '张三', projectId: 'p1', archived: true, hasFrozenVersion: true })
    session.clear()
    expect(session.token).toBe('')
    expect(session.name).toBe('')
    expect(session.projectId).toBe('')
    expect(session.archived).toBe(false)
    expect(session.hasFrozenVersion).toBe(false)
    expect(localStorage.getItem('cma.token')).toBeNull()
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
  })

  it('can 按角色判断，归档项目仅保留 VIEW', () => {
    const session = useSession()
    session.setRole('PM')
    expect(session.can('MEMBER')).toBe(true)
    expect(session.can('FREEZE')).toBe(true)
    expect(session.can('TASK')).toBe(false)

    session.$patch({ archived: true })
    expect(session.can('VIEW')).toBe(true)
    expect(session.can('FREEZE')).toBe(false)

    session.setRole('CUSTOMER')
    session.$patch({ archived: false })
    expect(session.can('VIEW')).toBe(true)
    expect(session.can('SURVEY')).toBe(true)
    expect(session.can('WORKBENCH')).toBe(false)
  })
})
