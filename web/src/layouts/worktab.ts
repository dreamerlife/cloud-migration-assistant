export interface WorkTab {
  path: string
  title: string
  fixed?: boolean
}

export type TabAction = 'current' | 'left' | 'right' | 'others' | 'all'

export const TAB_ACTION_ORDER: TabAction[] = ['current', 'left', 'right', 'others', 'all']

/** 路由首次出现时追加标签页，已存在则不重复 */
export function openWorkTab(tabs: WorkTab[], tab: WorkTab): WorkTab[] {
  return tabs.some((item) => item.path === tab.path) ? tabs : [...tabs, tab]
}

/** 按 QDS-FE 4.4 关闭标签：固定标签（meta.fixedTab）不参与关闭 */
export function closeWorkTabs(tabs: WorkTab[], action: TabAction, targetPath: string): WorkTab[] {
  if (action === 'all') return tabs.filter((tab) => tab.fixed)
  const index = tabs.findIndex((tab) => tab.path === targetPath)
  if (index < 0) return tabs
  switch (action) {
    case 'current':
      return tabs.filter((tab, i) => i !== index || tab.fixed)
    case 'left':
      return tabs.filter((tab, i) => i >= index || tab.fixed)
    case 'right':
      return tabs.filter((tab, i) => i <= index || tab.fixed)
    case 'others':
      return tabs.filter((tab, i) => i === index || tab.fixed)
  }
}

export function isTabActionDisabled(tabs: WorkTab[], action: TabAction, targetPath: string): boolean {
  const index = tabs.findIndex((tab) => tab.path === targetPath)
  if (index < 0) return true
  const target = tabs[index]
  switch (action) {
    case 'current':
      return !!target.fixed || tabs.length <= 1
    case 'left':
      return !tabs.slice(0, index).some((tab) => !tab.fixed)
    case 'right':
      return !tabs.slice(index + 1).some((tab) => !tab.fixed)
    case 'others':
      return !tabs.some((tab, i) => i !== index && !tab.fixed)
    case 'all':
      return !tabs.some((tab) => !tab.fixed)
  }
}

/** 当前激活标签被关闭时，给出跳转目标：优先被操作标签，其次右侧、左侧、首个标签 */
export function resolveActivePath(before: WorkTab[], after: WorkTab[], activePath: string, targetPath: string): string | null {
  if (after.some((tab) => tab.path === activePath)) return null
  if (after.some((tab) => tab.path === targetPath)) return targetPath
  const index = before.findIndex((tab) => tab.path === targetPath)
  return after[index]?.path ?? after[index - 1]?.path ?? after[0]?.path ?? '/'
}
