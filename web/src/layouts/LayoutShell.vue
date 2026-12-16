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
              <el-button text class="icon-btn" @click="menuOpen = !menuOpen"><el-icon><Fold /></el-icon></el-button>
              <el-button text class="icon-btn" @click="reload"><el-icon><Refresh /></el-icon></el-button>
              <el-breadcrumb separator="/" class="ml-3">
                <el-breadcrumb-item v-for="m in route.matched.filter((r) => r.meta?.title)" :key="m.path">
                  {{ m.meta.title }}
                </el-breadcrumb-item>
              </el-breadcrumb>
            </template>
            <slot name="header-extra" />
          </div>

          <div class="header-right">
            <div class="search-trigger" @click="$emit('search')">
              <el-icon><Search /></el-icon><span>搜索</span><kbd>⌘K</kbd>
            </div>
            <el-button text class="icon-btn" @click="toggleFullscreen"><el-icon><FullScreen /></el-icon></el-button>
            <el-badge is-dot :hidden="!hasNotice"><el-button text class="icon-btn"><el-icon><Bell /></el-icon></el-button></el-badge>
            <el-button text class="icon-btn" @click="$emit('settings')"><el-icon><Setting /></el-icon></el-button>
            <el-dropdown>
              <el-avatar :size="32" :src="avatar" class="ml-2 cursor-pointer">{{ userInitial }}</el-avatar>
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
              :class="{ active: tab.path === route.path }"
              @click="router.push(tab.path)"
            >
              {{ tab.title }}
              <el-icon v-if="!tab.fixed && tabs.length > 1" class="close" @click.stop="closeTab(tab.path)"><Close /></el-icon>
            </li>
          </ul>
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
  import { defineComponent, h, nextTick, ref, watch, computed, type PropType, type VNode } from 'vue'
  import { useRoute, useRouter, type RouteRecordRaw } from 'vue-router'
  import { useWindowSize, useFullscreen } from '@vueuse/core'
  import { ElMenuItem, ElSubMenu } from 'element-plus/es/components/menu/index'
  import { ElIcon } from 'element-plus/es/components/icon/index'
  import {
    Fold,
    Refresh,
    Search,
    FullScreen,
    Bell,
    Setting,
    Close,
    Odometer,
    Aim,
    Monitor,
    Document,
    DataAnalysis,
    FolderOpened,
    Menu,
    QuestionFilled
  } from '@element-plus/icons-vue'

  // 菜单图标按 meta.icon 名称取组件，避免引入整个图标库
  const MENU_ICONS: Record<string, unknown> = {
    Odometer,
    Aim,
    Monitor,
    Document,
    DataAnalysis,
    FolderOpened,
    Setting,
    Menu,
    QuestionFilled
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
    }>(),
    { menuType: 'left', systemName: '', logo: '/logo.svg', avatar: '', userName: '', containerWidth: '100%', showWorkTab: true, hasNotice: false }
  )
  defineEmits<{ (e: 'search'): void; (e: 'settings'): void; (e: 'logout'): void }>()

  const userInitial = computed(() => (props.userName ? props.userName.trim().charAt(0).toUpperCase() : ''))

  const route = useRoute()
  const router = useRouter()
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
  const tabs = ref<{ path: string; title: string; fixed?: boolean }[]>([])
  watch(
    () => route.path,
    () => {
      if (!route.meta?.title || route.meta?.isFullPage) return
      if (!tabs.value.find((t) => t.path === route.path)) {
        tabs.value.push({ path: route.path, title: route.meta.title as string, fixed: !!route.meta.fixedTab })
      }
    },
    { immediate: true }
  )
  function closeTab(path: string) {
    const i = tabs.value.findIndex((t) => t.path === path)
    tabs.value.splice(i, 1)
    if (path === route.path) router.push(tabs.value[Math.max(0, i - 1)]?.path || '/')
  }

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
            const title = () => [icon(m.meta?.icon as string | undefined), h('span', m.meta?.title as string)]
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
    }

    :deep(.el-menu) {
      border-right: 0;
    }

    /* design 主题：菜单项左右内缩 8px + 圆角 6px，选中为主色浅底"胶囊" */
    :deep(.el-menu-design) {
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
      width: 36px;
      height: 36px;
      font-size: 18px;
      color: var(--art-gray-700);
    }

    .search-trigger {
      display: flex;
      align-items: center;
      gap: 4px;
      width: 160px;
      height: 36px;
      padding: 0 10px;
      font-size: 12px;
      color: var(--art-gray-500);
      cursor: pointer;
      border: 1px solid var(--art-gray-400);
      border-radius: var(--radius-sm);

      kbd {
        margin-left: auto;
        padding: 0 6px;
        border: 1px solid var(--art-gray-400);
        border-radius: 4px;
      }
    }
  }

  .work-tab {
    padding: 0 var(--layout-content-gutter, 20px);
    margin-bottom: 12px;
    overflow: hidden;

    ul {
      display: flex;
      gap: 6px;
      margin: 0;
      padding: 0;
      white-space: nowrap;
      list-style: none;
    }

    li {
      display: inline-flex;
      align-items: center;
      height: var(--worktab-height, 32px);
      padding: 0 8px 0 12px;
      font-size: var(--worktab-font-size, 12px);
      color: var(--art-gray-600);
      cursor: pointer;
      background: var(--default-box-color);
      border: 1px solid var(--art-card-border);
      border-radius: var(--worktab-radius);

      &:hover,
      &.active {
        color: var(--theme-color);
      }

      .close {
        margin-left: 4px;
        padding: 2px;
        font-size: 10px;
        border-radius: 50%;

        &:hover {
          background: var(--art-gray-200);
        }
      }
    }
  }

  .app-content {
    flex: 1;

    .layout-content {
      box-sizing: border-box;
      width: calc(100% - var(--layout-content-gutter, 20px) * 2);
      margin: auto;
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
