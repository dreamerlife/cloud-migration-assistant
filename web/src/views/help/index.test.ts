import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { describe, expect, it } from 'vitest'
import { menuRoutes } from '@/router/menu'
import { useSession } from '@/stores/session'
import { makeProject } from '@/test/factories'
import Help from './index.vue'

async function openHelp(hash = '') {
  setActivePinia(createPinia())
  const session = useSession()
  const router = createRouter({
    history: createMemoryHistory(),
    routes: menuRoutes.map(({ name, path }) => ({ name, path: '/' + path, component: Help }))
  })
  await router.push('/help' + hash)
  const wrapper = mount(Help, { global: { plugins: [router] } })
  return { wrapper, router, session }
}

describe('使用说明', () => {
  it('首次进入可按数据来源分流，导入清单无需经过节点注册', async () => {
    const { wrapper, router } = await openHelp()
    expect(wrapper.get('article').text()).toContain('项目列表')
    expect(wrapper.findAll('article .choices a')).toHaveLength(4)
    await wrapper.get('article a[href="/help#import"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.hash).toBe('#import')
    expect(wrapper.get('article').text()).toContain('上传并比对')
    expect(wrapper.get('article').text()).toContain('确认合并')
    await router.push('/help#unknown')
    expect(wrapper.get('article').attributes('id')).toBe('start')
  })

  it('保留三个历史入口，章节间可以直接跳转', async () => {
    const { wrapper, router } = await openHelp('#node-register')
    expect(wrapper.get('article').text()).toContain('自动探测')
    await wrapper.get('article a[href="/help#credentials"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('article').text()).toContain('cma-node trust-ssh')
    await router.push('/help#agent-install')
    expect(wrapper.get('article').text()).toContain('管理员 PowerShell')
    await router.push('/help#node-upgrade')
    expect(wrapper.get('article').text()).toContain('sha256sum')
  })

  it('业务入口随项目与权限变化，帮助内容始终可读', async () => {
    const { wrapper, session, router } = await openHelp('#direct')
    expect(wrapper.find('.open-page').exists()).toBe(false)
    session.setProjects([makeProject({ roles: ['ENGINEER'] })])
    await flushPromises()
    expect(wrapper.get('.open-page').attributes('href')).toBe('/discovery-tasks')
    session.archived = true
    await flushPromises()
    expect(wrapper.find('.open-page').exists()).toBe(false)
    await router.push('/help#inventory')
    expect(wrapper.get('.open-page').attributes('href')).toBe('/discovery-inventory')
    session.setRoles(['CUSTOMER'])
    await flushPromises()
    expect(wrapper.find('.open-page').exists()).toBe(false)
    expect(wrapper.get('article').text()).toContain('性能曲线')
  })

  it('账号章节按管理员身份提供对应入口', async () => {
    const { wrapper, session } = await openHelp('#account')
    expect(wrapper.find('.open-page').exists()).toBe(false)
    session.adminLevel = 'TENANT_ADMIN'
    await flushPromises()
    expect(wrapper.get('.open-page').attributes('href')).toBe('/tenant/accounts')
    session.adminLevel = 'PLATFORM_ADMIN'
    await flushPromises()
    expect(wrapper.get('.open-page').attributes('href')).toBe('/platform/tenants')
  })

  it('所有章节及流程链接都有对应内容，页面不含内部编号', async () => {
    const { wrapper, router } = await openHelp()
    const urls = wrapper.findAll('nav a').map(link => link.attributes('href'))
    expect(new Set(urls).size).toBe(urls.length)
    for (const url of urls) {
      if (!url) throw new Error('使用说明目录缺少链接')
      await router.push(url)
      const article = wrapper.get('article')
      expect(article.attributes('id')).toBe(url.split('#')[1])
      expect(article.findAll('ol > li').length).toBeGreaterThanOrEqual(2)
      expect(article.text()).not.toMatch(/QDS-FE|PRD|ADR-\d|\bT\d+-\d+|\b[A-Z]+-\d{2}\b|20\d\d-\d\d-\d\d|待实测/)
      for (const link of article.findAll('a[href^="/help#"]')) expect(urls).toContain(link.attributes('href'))
    }
  })
})
