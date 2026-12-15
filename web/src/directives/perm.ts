import type { Directive } from 'vue'
import type { Perm } from '@/types/role'
import { useSession } from '@/stores/session'

export const DENIED_TITLE = '当前角色无此权限'

// 无权限：按钮置灰，悬停提示（PRD PJ-04）
export const vPerm: Directive<HTMLElement, Perm> = {
  mounted: apply,
  updated: apply
}

function apply(el: HTMLElement, binding: { value: Perm }) {
  const ok = useSession().can(binding.value)
  el.toggleAttribute('disabled', !ok)
  el.setAttribute('aria-disabled', String(!ok))
  el.classList.toggle('is-disabled', !ok)
  el.title = ok ? '' : DENIED_TITLE
}
