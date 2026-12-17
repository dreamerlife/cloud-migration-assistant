import { createI18n } from 'vue-i18n'

export const messages = {
  'zh-CN': {
    app: {
      name: '云迁移助手'
    },
    common: {
      search: '搜索',
      logout: '退出登录',
      selectProject: '选择项目'
    },
    worktab: {
      actions: '标签操作',
      current: '关闭当前',
      left: '关闭左侧',
      right: '关闭右侧',
      others: '关闭其他',
      all: '关闭全部'
    }
  }
}

export const i18n = createI18n({
  legacy: false,
  locale: 'zh-CN',
  fallbackLocale: 'zh-CN',
  messages
})
