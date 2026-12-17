import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { i18n } from '@/i18n'
import LayoutShell from './LayoutShell.vue'

const Blank = defineComponent({ render: () => null })

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: Blank, meta: { title: '工作台', fixedTab: true } },
      { path: '/a', component: Blank, meta: { title: '页面 A' } },
      { path: '/b', component: Blank, meta: { title: '页面 B' } },
      { path: '/c', component: Blank, meta: { title: '页面 C' } }
    ]
  })
}

async function mountShell(initial = '/') {
  const router = makeRouter()
  await router.push(initial)
  await router.isReady()
  const wrapper = mount(LayoutShell, {
    props: { menuList: [], systemName: '测试系统', userName: '张三' },
    global: { plugins: [router, i18n] }
  })
  await flushPromises()
  return { wrapper, router }
}

function tabTexts(wrapper: ReturnType<typeof mount>): string[] {
  return wrapper.findAll('.work-tab li').map((item) => item.text())
}

describe('LayoutShell 标签页交互（QDS-FE 4.4）', () => {
  it('随路由追加标签，右键关闭其他保留当前与固定标签', async () => {
    const { wrapper, router } = await mountShell('/')
    await router.push('/a')
    await flushPromises()
    await router.push('/b')
    await flushPromises()
    await router.push('/c')
    await flushPromises()
    expect(tabTexts(wrapper)).toEqual(['工作台', '页面 A', '页面 B', '页面 C'])

    const tabB = wrapper.findAll('.work-tab li').find((item) => item.text() === '页面 B')
    await tabB!.trigger('contextmenu')
    await flushPromises()

    const menu = document.body.querySelector('.work-tab-context')
    expect(menu).not.toBeNull()
    const closeOthers = Array.from(menu!.querySelectorAll('li')).find(
      (item) => item.textContent?.trim() === '关闭其他'
    )
    closeOthers!.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    await flushPromises()

    expect(tabTexts(wrapper)).toEqual(['工作台', '页面 B'])
    expect(router.currentRoute.value.path).toBe('/b')
  })

  it('固定标签不可关闭，右键菜单禁用关闭当前', async () => {
    const { wrapper } = await mountShell('/')
    expect(tabTexts(wrapper)).toEqual(['工作台'])
    expect(wrapper.find('.work-tab li .close').exists()).toBe(false)

    await wrapper.find('.work-tab li').trigger('contextmenu')
    await flushPromises()
    const closeCurrent = Array.from(document.body.querySelectorAll('.work-tab-context li')).find(
      (item) => item.textContent?.trim() === '关闭当前'
    )
    expect(closeCurrent?.classList.contains('disabled')).toBe(true)
  })
})
