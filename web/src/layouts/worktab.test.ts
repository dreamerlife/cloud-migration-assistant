import { describe, expect, it } from 'vitest'
import {
  closeWorkTabs,
  isTabActionDisabled,
  openWorkTab,
  resolveActivePath,
  TAB_ACTION_ORDER,
  type WorkTab
} from './worktab'

function tabs(): WorkTab[] {
  return [
    { path: '/home', title: '首页', fixed: true },
    { path: '/a', title: 'A' },
    { path: '/b', title: 'B' },
    { path: '/c', title: 'C' }
  ]
}

describe('WorkTab 标签页操作（QDS-FE 4.4）', () => {
  it('追加标签并去重', () => {
    const list = openWorkTab([{ path: '/a', title: 'A' }], { path: '/b', title: 'B' })
    expect(list.map((tab) => tab.path)).toEqual(['/a', '/b'])
    expect(openWorkTab(list, { path: '/a', title: 'A' })).toBe(list)
  })

  it('关闭当前标签，固定标签保留', () => {
    expect(closeWorkTabs(tabs(), 'current', '/b').map((tab) => tab.path)).toEqual(['/home', '/a', '/c'])
    expect(closeWorkTabs(tabs(), 'current', '/home').map((tab) => tab.path)).toEqual([
      '/home',
      '/a',
      '/b',
      '/c'
    ])
  })

  it('关闭左侧、右侧、其他与全部', () => {
    expect(closeWorkTabs(tabs(), 'left', '/b').map((tab) => tab.path)).toEqual(['/home', '/b', '/c'])
    expect(closeWorkTabs(tabs(), 'right', '/b').map((tab) => tab.path)).toEqual(['/home', '/a', '/b'])
    expect(closeWorkTabs(tabs(), 'others', '/b').map((tab) => tab.path)).toEqual(['/home', '/b'])
    expect(closeWorkTabs(tabs(), 'all', '/b').map((tab) => tab.path)).toEqual(['/home'])
  })

  it('固定标签与单标签下关闭当前不可用', () => {
    expect(isTabActionDisabled(tabs(), 'current', '/home')).toBe(true)
    expect(isTabActionDisabled(tabs(), 'current', '/b')).toBe(false)
    expect(isTabActionDisabled([{ path: '/a', title: 'A' }], 'current', '/a')).toBe(true)
    expect(isTabActionDisabled([{ path: '/a', title: 'A', fixed: true }], 'all', '/a')).toBe(true)
  })

  it('按位置判断关闭动作是否可用', () => {
    expect(isTabActionDisabled(tabs(), 'left', '/a')).toBe(true)
    expect(isTabActionDisabled(tabs(), 'left', '/b')).toBe(false)
    expect(isTabActionDisabled(tabs(), 'right', '/c')).toBe(true)
    expect(isTabActionDisabled(tabs(), 'right', '/b')).toBe(false)
    expect(isTabActionDisabled(tabs(), 'others', '/a')).toBe(false)
    expect(isTabActionDisabled(tabs(), 'current', '/missing')).toBe(true)
  })

  it('所有动作都有标签与顺序', () => {
    expect(TAB_ACTION_ORDER).toEqual(['current', 'left', 'right', 'others', 'all'])
  })

  it('激活标签仍存在时不跳转；被关闭时跳到被操作标签或相邻标签', () => {
    const before = tabs()
    const afterCloseB = closeWorkTabs(before, 'current', '/b')
    expect(resolveActivePath(before, afterCloseB, '/a', '/b')).toBeNull()
    expect(resolveActivePath(before, afterCloseB, '/b', '/b')).toBe('/c')

    const afterCloseLeft = closeWorkTabs(before, 'left', '/b')
    expect(resolveActivePath(before, afterCloseLeft, '/a', '/b')).toBe('/b')

    const afterCloseAll = closeWorkTabs(before, 'all', '/b')
    expect(resolveActivePath(before, afterCloseAll, '/c', '/b')).toBe('/home')

    expect(resolveActivePath(before, [], '/a', '/b')).toBe('/')
  })
})
