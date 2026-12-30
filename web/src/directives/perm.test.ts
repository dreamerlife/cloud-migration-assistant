import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { DirectiveBinding, ObjectDirective } from 'vue'
import { DENIED_TITLE, vPerm } from './perm'
import { useSession } from '@/stores/session'
import type { Perm } from '@/types/role'

const directive = vPerm as ObjectDirective<HTMLElement, Perm>

function binding(value: Perm): DirectiveBinding<Perm> {
  return { value, oldValue: null, arg: undefined, modifiers: {}, dir: directive as never, instance: null as never }
}

function run(hook: 'mounted' | 'updated', el: HTMLElement, perm: Perm) {
  directive[hook]?.(el, binding(perm), null as never, null as never)
}

describe('v-perm', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('有权限时按钮可用且无提示', () => {
    useSession().setRoles(['ENGINEER'])
    const el = document.createElement('button')
    run('mounted', el, 'TASK')
    expect(el.hasAttribute('disabled')).toBe(false)
    expect(el.getAttribute('aria-disabled')).toBe('false')
    expect(el.classList.contains('is-disabled')).toBe(false)
    expect(el.title).toBe('')
  })

  it('无权限时按钮置灰并给出悬停提示', () => {
    useSession().setRoles(['CUSTOMER'])
    const el = document.createElement('button')
    el.classList.add('is-disabled')
    run('mounted', el, 'TASK')
    expect(el.hasAttribute('disabled')).toBe(true)
    expect(el.getAttribute('aria-disabled')).toBe('true')
    expect(el.classList.contains('is-disabled')).toBe(true)
    expect(el.title).toBe(DENIED_TITLE)
  })

  it('权限变化后 updated 重新计算状态', () => {
    const session = useSession()
    session.setRoles(['ENGINEER'])
    const el = document.createElement('button')
    run('mounted', el, 'FREEZE')
    expect(el.hasAttribute('disabled')).toBe(true)

    session.setRoles(['ARCHITECT'])
    run('updated', el, 'FREEZE')
    expect(el.hasAttribute('disabled')).toBe(false)
    expect(el.title).toBe('')
  })

  it('归档项目仅 VIEW 可用', () => {
    const session = useSession()
    session.setRoles(['ENGINEER'])
    session.$patch({ archived: true })
    const el = document.createElement('button')
    run('mounted', el, 'VIEW')
    expect(el.hasAttribute('disabled')).toBe(false)
    run('updated', el, 'TASK')
    expect(el.hasAttribute('disabled')).toBe(true)
  })
})
