<!-- 应用布局：按角色过滤的真实菜单、项目切换、当前角色与退出登录 · @spec QDS-FE v1.1.0 -->
<template>
  <LayoutShell
    :menu-list="menus"
    :system-name="t('app.name')"
    :user-name="session.name || session.email"
    :show-search="false"
    :show-notice="false"
    :show-settings="false"
    @logout="onLogout"
  >
    <template #header-extra>
      <el-select
        v-if="session.projects.length"
        :model-value="session.projectId"
        class="project-select"
        :placeholder="t('common.selectProject')"
        @change="onProjectChange"
      >
        <el-option v-for="p in session.projects" :key="p.id" :label="p.name" :value="p.id" />
      </el-select>
      <el-tag v-if="roleName" size="small">{{ roleName }}</el-tag>
      <el-tag v-if="session.archived" size="small" type="warning">已归档</el-tag>
    </template>

    <template #user-menu>
      <el-dropdown-item disabled>{{ session.name || session.email }}</el-dropdown-item>
      <el-dropdown-item v-if="session.tenantId" @click="copy(session.tenantId)">
        租户标识 · {{ session.tenantId }}
      </el-dropdown-item>
      <el-dropdown-item divided @click="onLogout">{{ t('common.logout') }}</el-dropdown-item>
    </template>
  </LayoutShell>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { useI18n } from 'vue-i18n'
  import LayoutShell from './LayoutShell.vue'
  import { menuRoutes, visibleMenus } from '@/router/menu'
  import { useSession } from '@/stores/session'
  import { copy } from '@/utils/activation'
  import { logoutSession } from '@/stores/bootstrap'
  import { ROLE_NAME, type Perm } from '@/types/role'

  const session = useSession()
  const route = useRoute()
  const router = useRouter()
  const { t } = useI18n()

  const menus = computed(() =>
    visibleMenus(menuRoutes, (perm: Perm) => session.can(perm), {
      hasProject: !!session.projectId,
      adminLevel: session.adminLevel
    })
  )
  const roleName = computed(() => (session.role ? ROLE_NAME[session.role] : ''))

  async function onProjectChange(projectId: string) {
    if (!session.selectProject(projectId)) return
    // 切换项目后当前页面可能不再有权限
    const perm = route.meta.perm as Perm | undefined
    if (perm && !session.can(perm)) await router.replace({ name: 'help' })
  }

  async function onLogout() {
    await logoutSession()
    await router.replace({ name: 'login' })
  }
</script>

<style scoped lang="scss">
  .project-select {
    width: 220px;
  }
</style>
