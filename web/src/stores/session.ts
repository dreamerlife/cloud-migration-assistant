import { defineStore } from 'pinia'
import type { Perm, Role } from '@/types/role'
import { PERMS } from '@/types/role'

const TOKEN_KEY = 'cma.token'

function readToken(): string {
  try {
    return typeof localStorage === 'undefined' ? '' : (localStorage.getItem(TOKEN_KEY) ?? '')
  } catch {
    return ''
  }
}

function writeToken(token: string) {
  try {
    if (typeof localStorage === 'undefined') return
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch {
    // 存储不可用时仅在内存中保留令牌
  }
}

export const useSession = defineStore('session', {
  state: () => ({
    token: readToken(),
    name: '',
    role: 'ENGINEER' as Role,
    projectId: '',
    archived: false,
    hasFrozenVersion: false
  }),
  getters: {
    isAuthenticated: (s) => s.token.length > 0,
    can: (s) => (p: Perm) => PERMS[p].includes(s.role) && !(s.archived && p !== 'VIEW')
  },
  actions: {
    setToken(token: string) {
      this.token = token
      writeToken(token)
    },
    setRole(role: Role) {
      this.role = role
    },
    clear() {
      this.token = ''
      this.name = ''
      this.projectId = ''
      this.archived = false
      this.hasFrozenVersion = false
      writeToken('')
    }
  }
})
