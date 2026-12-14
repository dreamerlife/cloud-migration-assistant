import { defineStore } from 'pinia'
import type { Perm, Role } from '@/types/role'
import { PERMS } from '@/types/role'

export const useSession = defineStore('session', {
  state: () => ({ name: '', role: 'ENGINEER' as Role, projectId: '', archived: false, hasFrozenVersion: false }),
  getters: {
    can: (s) => (p: Perm) => PERMS[p].includes(s.role) && !(s.archived && p !== 'VIEW')
  }
})
