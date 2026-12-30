<!--
  @spec QDS-FE v1.0.0 · 青屿前端设计规范 · Qingyu Design
  布局外壳模板
  仅依赖 Element Plus + vue-router，不依赖 Art Design Pro 的 Art* 组件，可直接放进其他 Vue3 项目。

  结构：
  ┌──────────┬───────────────────────────────────────────┐
  │ aside    │ header（sticky, 60px）                       │
  │ 侧栏     │  ├ 左：折叠按钮 · 刷新 · 面包屑              │
  │ 230px    │  └ 右：搜索(⌘K) · 全屏 · 通知 · 设置 · 用户   │
  │ /64px    │ worktab（32px 标签条，可关闭/右键菜单）       │
  │ Logo 60px│ content（width: calc(100% - 40px)）           │
  │ el-menu  │  └ RouterView + Transition + KeepAlive        │
  └──────────┴───────────────────────────────────────────┘
  ≤800px：侧栏变 fixed 抽屉 + 半透明遮罩

  menuType 支持 'left' | 'top'（规范另定义 'top-left' 混合、'dual-menu' 双栏，见 DESIGN_SPEC 4.1）
-->
<template>
  <div class="app-layout" :class="{ 'is-mobile': isMobile }">
    <!-- ========== 左侧菜单 ========== -->
    <aside v-if="menuType === 'left'" class="layout-sidebar" :class="{ collapsed: !menuOpen }">
      <div class="sidebar-header" @click="router.push('/')">
        <img class="logo" :src="logo" alt="logo" />
        <span class="system-name" :style="{ opacity: menuOpen ? 1 : 0 }">{{ systemName }}</span>
      </div>
      <el-scrollbar class="sidebar-scroll">
        <el-menu
          class="el-menu-design"
          :collapse="!menuOpen"
          :default-active="route.path"
          :unique-opened="true"
          router
        >
          <MenuTree :list="menuList" />
        </el-menu>
      </el-scrollbar>
      <!-- 移动端遮罩 -->
      <div v-if="isMobile && menuOpen" class="menu-mask" @click="menuOpen = false" />
    </aside>

    <main class="app-main">
      <!-- ========== 顶栏 ========== -->
      <header class="app-header">
        <div class="header-bar">
          <div class="header-left">
            <template v-if="menuType === 'top'">
              <img class="logo ml-4" :src="logo" alt="logo" />
              <el-menu mode="horizontal" class="header-menu" :default-active="route.path" :ellipsis="true" router>
                <MenuTree :list="menuList" />
              </el-menu>
            </template>
            <template v-else>
              <el-button text class="icon-btn" @click="menuOpen = !menuOpen">
                <el-icon><component :is="menuOpen ? IconMenuFold : IconMenuUnfold" /></el-icon>
              </el-button>
              <el-button text class="icon-btn" @click="reload"><el-icon><IconRefresh /></el-icon></el-button>
              <el-breadcrumb separator="/" class="ml-3">
                <el-breadcrumb-item v-for="m in route.matched.filter((r) => r.meta?.title)" :key="m.path">
                  {{ m.meta.title }}
                </el-breadcrumb-item>
              </el-breadcrumb>
            </template>
            <slot name="header-extra" />
          </div>

          <div class="header-right">
            <div v-if="showSearch" class="search-trigger" @click="$emit('search')">
              <el-icon><IconSearch /></el-icon><span>{{ t('common.search') }}</span><kbd>⌘K</kbd>
            </div>
            <el-button v-if="showFullscreen" text class="icon-btn" @click="toggleFullscreen">
              <el-icon><IconFullscreen /></el-icon>
            </el-button>
            <el-badge v-if="showNotice" is-dot :hidden="!hasNotice">
              <el-button text class="icon-btn"><el-icon><IconBell /></el-icon></el-button>
            </el-badge>
            <el-button v-if="showSettings" text class="icon-btn" @click="$emit('settings')">
              <el-icon><IconSetting /></el-icon>
            </el-button>
            <el-dropdown>
              <el-avatar :size="32" :src="avatar" class="ml-2 cursor-pointer user-avatar">{{ userInitial }}</el-avatar>
              <template #dropdown>
                <el-dropdown-menu>
                  <slot name="user-menu">
                    <el-dropdown-item @click="$emit('logout')">退出登录</el-dropdown-item>
                  </slot>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </div>

        <!-- ========== 标签页 WorkTab ========== -->
        <div v-if="showWorkTab" class="work-tab">
          <ul>
            <li
              v-for="tab in tabs"
              :key="tab.path"
              :class="{ active: tab.path === route.path, fixed: tab.fixed }"
              @click="router.push(tab.path)"
              @contextmenu.stop.prevent="openContextMenu($event, tab.path)"
            >
              {{ tab.title }}
              <el-icon v-if="!tab.fixed && tabs.length > 1" class="close" @click.stop="applyTabAction('current', tab.path)">
                <IconClose />
              </el-icon>
            </li>
          </ul>
          <el-dropdown trigger="click" placement="bottom-end" @command="onDropdownCommand">
            <button class="work-tab-more" type="button" :aria-label="t('worktab.actions')">
              <el-icon><IconArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="item in dropdownActions"
                  :key="item.action"
                  :command="item.action"
                  :disabled="item.disabled"
                  :divided="item.action === 'all'"
                >
                  {{ item.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <Teleport to="body">
            <ul
              v-if="contextVisible"
              class="work-tab-context"
              :style="{ left: `${contextX}px`, top: `${contextY}px` }"
            >
              <li
                v-for="item in contextActions"
                :key="item.action"
                :class="{ disabled: item.disabled, divided: item.action === 'all' }"
                @click.stop="applyTabAction(item.action, contextPath)"
              >
                {{ item.label }}
              </li>
            </ul>
          </Teleport>
        </div>
      </header>

      <!-- ========== 内容区 ========== -->
      <section class="app-content">
        <div class="layout-content" :style="{ maxWidth: containerWidth }">
          <RouterView v-if="alive" v-slot="{ Component, route: r }">
            <Transition name="slide-left" mode="out-in" appear>
              <KeepAlive :max="10">
                <component :is="Component" v-if="r.meta.keepAlive" :key="r.path" />
              </KeepAlive>
            </Transition>
            <Transition name="slide-left" mode="out-in" appear>
              <component :is="Component" v-if="!r.meta.keepAlive" :key="r.path" />
            </Transition>
          </RouterView>
        </div>
      </section>
    </main>
  </div>
</template>

<script setup lang="ts">
  // 布局来自 QDS-FE templates/layout/LayoutShellTemplate.vue
  import {
    defineComponent,
    h,
    nextTick,
    ref,
    watch,
    computed,
    onMounted,
    onBeforeUnmount,
    type Component,
    type PropType,
    type VNode
  } from 'vue'
  import { useRoute, useRouter, type RouteRecordRaw } from 'vue-router'
  import { useI18n } from 'vue-i18n'
  import { useWindowSize, useFullscreen } from '@vueuse/core'
  import { ElMenuItem, ElSubMenu } from 'element-plus/es/components/menu/index'
  import { ElIcon } from 'element-plus/es/components/icon/index'
  // 图标统一使用 Iconify Remix（ri:*），按需编译为内联 SVG（QDS-FE 4.2 / 4.3）
  import IconMenuFold from '~icons/ri/menu-fold-line'
  import IconMenuUnfold from '~icons/ri/menu-unfold-line'
  import IconRefresh from '~icons/ri/refresh-line'
  import IconSearch from '~icons/ri/search-line'
  import IconFullscreen from '~icons/ri/fullscreen-line'
  import IconBell from '~icons/ri/notification-3-line'
  import IconSetting from '~icons/ri/settings-3-line'
  import IconClose from '~icons/ri/close-line'
  import IconArrowDown from '~icons/ri/arrow-down-s-line'
  import IconDashboard from '~icons/ri/dashboard-line'
  import IconRadar from '~icons/ri/radar-line'
  import IconServer from '~icons/ri/server-line'
  import IconFileList from '~icons/ri/file-list-3-line'
  import IconChart from '~icons/ri/bar-chart-box-line'
  import IconFolderTransfer from '~icons/ri/folder-transfer-line'
  import IconFolder from '~icons/ri/folder-3-line'
  import IconQuestion from '~icons/ri/question-line'
  import IconBuilding from '~icons/ri/building-2-line'
  import IconUserAdd from '~icons/ri/user-add-line'
  import {
    TAB_ACTION_ORDER,
    closeWorkTabs,
    isTabActionDisabled,
    openWorkTab,
    resolveActivePath,
    type TabAction,
    type WorkTab
  } from './worktab'

  // 菜单图标按 meta.icon（Iconify 名称）取组件
  const MENU_ICONS: Record<string, Component> = {
    'ri:dashboard-line': IconDashboard,
    'ri:radar-line': IconRadar,
    'ri:server-line': IconServer,
    'ri:file-list-3-line': IconFileList,
    'ri:bar-chart-box-line': IconChart,
    'ri:folder-transfer-line': IconFolderTransfer,
    'ri:settings-3-line': IconSetting,
    'ri:folder-3-line': IconFolder,
    'ri:question-line': IconQuestion,
    'ri:building-2-line': IconBuilding,
    'ri:user-add-line': IconUserAdd
  }

  const props = withDefaults(
    defineProps<{
      menuList?: RouteRecordRaw[]
      menuType?: 'left' | 'top'
      systemName?: string
      logo?: string
      avatar?: string
      userName?: string
      containerWidth?: '100%' | '1200px'
      showWorkTab?: boolean
      hasNotice?: boolean
      showSearch?: boolean
      showFullscreen?: boolean
      showNotice?: boolean
      showSettings?: boolean
    }>(),
    {
      menuType: 'left',
      systemName: '',
      logo: '/logo.svg',
      avatar: '',
      userName: '',
      containerWidth: '100%',
      showWorkTab: true,
      hasNotice: false,
      showSearch: true,
      showFullscreen: true,
      showNotice: true,
      showSettings: true
    }
  )
  defineEmits<{ (e: 'search'): void; (e: 'settings'): void; (e: 'logout'): void }>()

  const userInitial = computed(() => (props.userName ? props.userName.trim().charAt(0).toUpperCase() : ''))

  const route = useRoute()
  const router = useRouter()
  const { t } = useI18n()
  const { width } = useWindowSize()
  const { toggle: toggleFullscreen } = useFullscreen()

  const isMobile = ref(false)
  const menuOpen = ref(true)
  watch(
    width,
    (w) => {
      isMobile.value = w <= 800
      if (isMobile.value) menuOpen.value = false
    },
    { immediate: true }
  )

  // 刷新当前页：卸载再挂载 RouterView
  const alive = ref(true)
  function reload() {
    alive.value = false
    nextTick(() => (alive.value = true))
  }

  // 标签页：随路由自动追加，meta.fixedTab 不可关闭
  const tabs = ref<WorkTab[]>([])
  watch(
    () => route.path,
    () => {
      if (!route.meta?.title || route.meta?.isFullPage) return
      tabs.value = openWorkTab(tabs.value, {
        path: route.path,
        title: route.meta.title as string,
        fixed: !!route.meta.fixedTab
      })
    },
    { immediate: true }
  )

  function tabActions(targetPath: string) {
    return TAB_ACTION_ORDER.map((action) => ({
      action,
      label: t(`worktab.${action}`),
      disabled: isTabActionDisabled(tabs.value, action, targetPath)
    }))
  }

  const activeTabPath = computed(() => (tabs.value.some((tab) => tab.path === route.path) ? route.path : ''))
  const dropdownActions = computed(() => tabActions(activeTabPath.value))

  function applyTabAction(action: TabAction, targetPath: string) {
    if (isTabActionDisabled(tabs.value, action, targetPath)) return
    const before = tabs.value
    const after = closeWorkTabs(before, action, targetPath)
    tabs.value = after
    const next = resolveActivePath(before, after, route.path, targetPath)
    if (next) router.push(next)
    contextVisible.value = false
  }

  function onDropdownCommand(command: string | number | object) {
    if (typeof command === 'string') applyTabAction(command as TabAction, activeTabPath.value)
  }

  // 右键菜单：与右端下拉按钮提供相同的关闭动作
  const contextVisible = ref(false)
  const contextX = ref(0)
  const contextY = ref(0)
  const contextPath = ref('')
  const contextActions = computed(() => tabActions(contextPath.value))

  function openContextMenu(event: MouseEvent, path: string) {
    contextPath.value = path
    contextX.value = Math.max(0, Math.min(event.clientX, window.innerWidth - 140))
    contextY.value = Math.max(0, Math.min(event.clientY, window.innerHeight - 180))
    contextVisible.value = true
  }

  function closeContextMenu() {
    contextVisible.value = false
  }

  function onKeydown(event: KeyboardEvent) {
    if (event.key === 'Escape') closeContextMenu()
  }

  onMounted(() => {
    document.addEventListener('click', closeContextMenu)
    document.addEventListener('keydown', onKeydown)
  })
  onBeforeUnmount(() => {
    document.removeEventListener('click', closeContextMenu)
    document.removeEventListener('keydown', onKeydown)
  })

  // 递归菜单：meta.title / meta.icon / meta.isHide
  const MenuTree = defineComponent({
    name: 'MenuTree',
    props: { list: { type: Array as PropType<RouteRecordRaw[]>, default: () => [] }, base: { type: String, default: '' } },
    setup(p) {
      const full = (base: string, path: string) => (path.startsWith('/') ? path : `${base}/${path}`.replace(/\/+/g, '/'))
      const icon = (name?: string): VNode | null => {
        const component = name ? MENU_ICONS[name] : undefined
        if (!component) return null
        return h(ElIcon, { class: 'menu-icon' }, { default: () => h(component as never) })
      }
      const render = (items: RouteRecordRaw[], base: string): VNode[] =>
        items
          .filter((m) => !m.meta?.isHide)
          .map((m) => {
            const path = full(base, m.path)
            const title = () => [
              icon(m.meta?.icon as string | undefined),
              h('span', m.meta?.title as string),
              m.meta?.showBadge ? h('i', { class: 'menu-badge' }) : null
            ]
            return m.children?.length
              ? h(ElSubMenu, { index: path, key: path }, { title, default: () => render(m.children!, path) })
              : h(ElMenuItem, { index: path, key: path }, { default: title })
          })
      return () => render(p.list, p.base)
    }
  })
</script>

<style scoped lang="scss">
  .app-layout {
    display: flex;
    width: 100%;
    min-height: 100vh;
    background: var(--default-bg-color);
  }

  /* ---------- 侧栏 ---------- */
  .layout-sidebar {
    flex-shrink: 0;
    width: var(--layout-sidebar-width, 230px);
    height: 100vh;
    background: var(--default-box-color);
    border-right: 1px solid var(--art-card-border);
    transition: width 0.25s;
    user-select: none;

    &.collapsed {
      width: var(--layout-sidebar-collapsed, 64px);
    }

    .sidebar-header {
      position: relative;
      display: flex;
      align-items: center;
      height: var(--layout-header-height, 60px);
      overflow: hidden;
      cursor: pointer;

      .logo {
        width: 26px;
        margin-left: 22px;
      }

      .system-name {
        margin-left: 10px;
        font-size: 18px;
        white-space: nowrap;
        color: var(--art-gray-800);
        transition: opacity 0.2s;
      }
    }

    &.collapsed .sidebar-header .logo {
      margin: 0 auto;
    }

    .sidebar-scroll {
      height: calc(100vh - var(--layout-header-height, 60px));
      scrollbar-width: none;

      :deep(.el-scrollbar__bar) {
        display: none;
      }
    }

    :deep(.el-menu) {
      border-right: 0;
    }

    /* design 主题：菜单项左右内缩 8px + 圆角 6px，选中为主色浅底"胶囊" */
    :deep(.el-menu-design) {
      --el-menu-text-color: var(--menu-text-color);
      --el-menu-active-color: var(--menu-active-color, var(--theme-color));

      padding-top: 4px;

      .el-sub-menu__title,
      .el-menu-item {
        width: calc(100% - var(--menu-item-inset, 8px) * 2);
        height: var(--menu-item-height, 42px) !important;
        margin: 0 0 var(--menu-item-gap, 4px) var(--menu-item-inset, 8px);
        line-height: var(--menu-item-height, 42px) !important;
        font-size: var(--menu-font-size, 14px);
        border-radius: var(--menu-item-radius, 6px);
      }

      .el-sub-menu__title:hover,
      .el-menu-item:not(.is-active):hover {
        background: var(--menu-hover-bg, var(--art-gray-200)) !important;
      }

      .el-menu-item.is-active {
        color: var(--menu-active-color, var(--theme-color)) !important;
        background: var(--menu-active-bg, var(--el-color-primary-light-9));
      }

      .menu-icon {
        margin-right: 8px;
        font-size: var(--menu-icon-size, 20px);
        color: var(--menu-icon-color);
      }

      .el-menu-item.is-active .menu-icon,
      .el-sub-menu.is-active > .el-sub-menu__title .menu-icon {
        color: var(--theme-color);
      }

      .el-sub-menu__icon-arrow {
        font-size: 13px;
        color: var(--art-gray-600);
      }

      .menu-badge {
        width: 6px;
        height: 6px;
        margin-left: auto;
        background: var(--badge-color);
        border-radius: 50%;
      }
    }
  }

  /* ---------- 主区 ---------- */
  .app-main {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
    height: 100vh;
    overflow: auto;
  }

  .app-header {
    position: sticky;
    top: 0;
    z-index: 50;
    background: var(--default-bg-color);
  }

  .header-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    height: var(--layout-header-height, 60px);
    padding-right: 16px;

    .header-left,
    .header-right {
      display: flex;
      align-items: center;
      gap: 10px;
      min-width: 0;
    }

    .header-left {
      flex: 1;
      padding-left: 12px;
    }

    .header-menu {
      flex: 1;
      border-bottom: 0;
      background: transparent;
    }

    .icon-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      width: 36px;
      height: 36px;
      padding: 0;
      font-size: 19px;
      color: var(--art-gray-700);
      border-radius: var(--el-border-radius-base);
      transition: background 0.2s;

      &:hover {
        background: var(--art-hover-color) !important;
      }
    }

    .search-trigger {
      display: flex;
      align-items: center;
      gap: 6px;
      width: 160px;
      height: 36px;
      padding: 0 10px;
      font-size: 12px;
      color: var(--art-gray-500);
      cursor: pointer;
      border: 1px solid var(--art-gray-400);
      border-radius: var(--radius-sm);

      .el-icon {
        font-size: 14px;
      }

      kbd {
        margin-left: auto;
        padding: 0 6px;
        font-family: inherit;
        font-size: 11px;
        border: 1px solid var(--art-gray-400);
        border-radius: 4px;
      }
    }
  }

  .user-avatar {
    color: var(--art-color);
    background: var(--avatar-bg);
  }

  .work-tab {
    display: flex;
    gap: 6px;
    align-items: center;
    padding: 0 var(--layout-content-gutter, 20px);
    margin-bottom: 12px;

    ul {
      display: flex;
      flex: 1;
      gap: 6px;
      min-width: 0;
      margin: 0;
      padding: 0;
      overflow-x: auto;
      white-space: nowrap;
      list-style: none;
      scrollbar-width: none;

      &::-webkit-scrollbar {
        display: none;
      }
    }

    li {
      display: inline-flex;
      gap: 2px;
      align-items: center;
      height: var(--worktab-height, 32px);
      padding: 0 8px 0 12px;
      font-size: var(--worktab-font-size, 12px);
      color: var(--art-gray-600);
      cursor: pointer;
      background: var(--default-box-color);
      border: 1px solid var(--art-card-border);
      border-radius: var(--worktab-radius);
      transition: color 0.2s;

      &:only-child,
      &.fixed {
        padding-right: 12px;
      }

      &:hover,
      &.active {
        color: var(--theme-color);
      }

      .close {
        display: inline-flex;
        margin-left: 2px;
        padding: 3px;
        font-size: 10px;
        border-radius: 50%;

        &:hover {
          background: var(--art-gray-200);
        }
      }
    }

    .work-tab-more {
      display: inline-flex;
      flex-shrink: 0;
      align-items: center;
      justify-content: center;
      width: 32px;
      height: 32px;
      padding: 0;
      font-size: 16px;
      color: var(--art-gray-600);
      cursor: pointer;
      background: var(--default-box-color);
      border: 1px solid var(--art-card-border);
      border-radius: var(--worktab-radius);

      &:hover {
        color: var(--theme-color);
      }
    }
  }

  .work-tab-context {
    position: fixed;
    z-index: 3000;
    min-width: 120px;
    padding: 4px;
    margin: 0;
    list-style: none;
    background: var(--default-box-color);
    border: 1px solid var(--art-card-border);
    border-radius: var(--radius-sm);
    box-shadow: var(--el-box-shadow-light);

    li {
      height: 32px;
      padding: 0 10px;
      font-size: 13px;
      line-height: 32px;
      color: var(--art-gray-700);
      cursor: pointer;
      border-radius: 4px;

      &:hover {
        color: var(--theme-color);
        background: var(--art-gray-200);
      }

      &.disabled {
        color: var(--art-gray-400);
        cursor: not-allowed;
        background: transparent;
      }

      &.divided {
        margin-top: 4px;
        border-top: 1px solid var(--default-border);
      }
    }
  }

  .app-content {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-height: 0;

    .layout-content {
      box-sizing: border-box;
      display: flex;
      flex: 1;
      flex-direction: column;
      width: calc(100% - var(--layout-content-gutter, 20px) * 2);
      min-height: 0;
      margin: 0 auto;
    }
  }

  /* ---------- 响应式（规范断点） ---------- */
  @media (width <= 1180px) {
    .app-main {
      height: 100dvh;
    }
  }

  @media (width <= 800px) {
    .layout-sidebar {
      position: fixed;
      top: 0;
      left: 0;
      z-index: 300;

      &.collapsed {
        width: 0;
        border-right: 0;
      }

      .menu-mask {
        position: fixed;
        inset: 0;
        z-index: -1;
        background: rgb(0 0 0 / 50%);
      }
    }

    .app-main {
      height: auto;
      overflow: visible;
    }
  }

  @media (width <= 640px) {
    .app-content .layout-content {
      width: calc(100% - 30px);
    }

    .work-tab {
      padding: 0 15px;
    }
  }

  /* 页面切换动画 slide-left（规范默认 pageTransition） */
  .slide-left-enter-active,
  .slide-left-leave-active {
    transition: all 0.25s ease;
  }

  .slide-left-enter-from {
    opacity: 0;
    transform: translateX(-20px);
  }

  .slide-left-leave-to {
    opacity: 0;
    transform: translateX(20px);
  }
</style>
