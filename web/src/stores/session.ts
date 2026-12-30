import { defineStore } from 'pinia'
import type { AdminLevel, Perm, Role } from '@/types/role'
import { PERMS, READ_PERMS } from '@/types/role'
import type { AuthUser, TokenResponse } from '@/api/auth'
import type { Project } from '@/api/projects'

const PERSIST_KEY = 'cma.session'

/** 持久化存储适配：令牌、刷新令牌与当前项目都为空时移除存储项 */
const sessionStorage = {
  getItem: (key: string) => (typeof localStorage === 'undefined' ? null : localStorage.getItem(key)),
  setItem: (key: string, value: string) => {
    if (typeof localStorage === 'undefined') return
    try {
      const state = JSON.parse(value) as { token?: string; refreshToken?: string; projectId?: string }
      if (!state.token && !state.refreshToken && !state.projectId) localStorage.removeItem(key)
      else localStorage.setItem(key, value)
    } catch {
      // 存储不可用时仅在内存中保留
    }
  }
}

export const useSession = defineStore('session', {
  state: () => ({
    token: '',
    refreshToken: '',
    userId: '',
    tenantId: '',
    email: '',
    name: '',
    /** 当前项目中的角色；未选择项目时为空 */
    roles: [] as Role[],
    /** 账号级管理身份；与项目角色正交 */
    adminLevel: null as AdminLevel | null,
    customerAccount: false,
    projectId: '',
    projectName: '',
    archived: false,
    /** 客户角色只能查看已定版结果（PRD 2.1）；定版接口在 T5 落地 */
    hasFrozenVersion: false,
    projects: [] as Project[],
    /** 会话与项目是否已加载完成 */
    ready: false
  }),
  persist: {
    key: PERSIST_KEY,
    storage: sessionStorage,
    pick: ['token', 'refreshToken', 'projectId']
  },
  getters: {
    isAuthenticated: (s) => s.token.length > 0,
    /** 当前角色是否具备该权限码，不考虑归档与定版（取消归档等归档后仍需可用的入口用它判断） */
    roleCan: (s) => (p: Perm) => s.roles.some(role => PERMS[p].includes(role)),
    /** 菜单与按钮权限（PRD PJ-04）：角色 + 归档只读 + 客户仅已定版 */
    can: (s) => (p: Perm) => {
      if (!s.roles.some(role => PERMS[p].includes(role))) return false
      if (s.archived && !READ_PERMS.includes(p)) return false
      if (s.roles.includes('CUSTOMER') && p === 'VIEW' && !s.hasFrozenVersion) return false
      return true
    },
    currentProject: (s) => s.projects.find((p) => p.id === s.projectId) ?? null,
    isPlatformAdmin: (s) => s.adminLevel === 'PLATFORM_ADMIN',
    isTenantAdmin: (s) => s.adminLevel === 'TENANT_ADMIN'
  },
  actions: {
    setToken(token: string) {
      this.token = token
    },
    setRoles(roles: Role[]) {
      this.roles = roles
    },
    applyUser(user: AuthUser) {
      this.userId = user.id
      this.tenantId = user.tenantId
      this.email = user.email
      this.name = user.name
      this.adminLevel = user.adminLevel ?? null
      this.customerAccount = user.customerAccount
    },
    /** 登录、刷新、接受邀请成功后写入令牌与账号 */
    applyTokens(result: TokenResponse) {
      this.setToken(result.accessToken)
      this.refreshToken = result.refreshToken
      this.applyUser(result.user)
    },
    /** 载入项目列表；保留仍可访问的已选项目，否则选第一个 */
    setProjects(projects: Project[]) {
      this.projects = projects
      const current = projects.find((p) => p.id === this.projectId) ?? projects[0]
      if (current) this.selectProject(current.id)
      else this.resetProject()
    },
    selectProject(projectId: string): boolean {
      const project = this.projects.find((p) => p.id === projectId)
      if (!project) return false
      this.projectId = project.id
      this.projectName = project.name
      this.setRoles(project.roles)
      this.archived = project.status === 'archived'
      this.hasFrozenVersion = false
      return true
    },
    /** 项目列表中某一项更新后同步当前项目状态（编辑、归档、取消归档） */
    syncProject(project: Project) {
      const index = this.projects.findIndex((p) => p.id === project.id)
      if (index >= 0) this.projects[index] = project
      else this.projects.push(project)
      if (project.id === this.projectId) this.selectProject(project.id)
    },
    resetProject() {
      this.projectId = ''
      this.projectName = ''
      this.roles = []
      this.archived = false
      this.hasFrozenVersion = false
    },
    clear() {
      this.token = ''
      this.refreshToken = ''
      this.userId = ''
      this.tenantId = ''
      this.email = ''
      this.name = ''
      this.adminLevel = null
      this.customerAccount = false
      this.projects = []
      this.ready = true
      this.resetProject()
    }
  }
})
