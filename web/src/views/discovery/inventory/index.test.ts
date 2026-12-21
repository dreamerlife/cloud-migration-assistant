import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { HostDetail, HostSummary } from '@/api/hosts'

const hostApi = vi.hoisted(() => ({ list: vi.fn(), detail: vi.fn(), filters: vi.fn(), sudoers: vi.fn() }))
const routerPush = vi.hoisted(() => vi.fn())
const routerReplace = vi.hoisted(() => vi.fn())
const route = vi.hoisted(() => ({ query: {} as Record<string, string> }))

vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ push: routerPush, replace: routerReplace })
}))

vi.mock('@/api/hosts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/hosts')>()
  return { ...actual, hostApi }
})

import InventoryView from './index.vue'
import ImportInventoryDialog from './ImportInventoryDialog.vue'
import { useSession } from '@/stores/session'

function makeHost(overrides: Partial<HostSummary> = {}): HostSummary {
  return {
    id: 'h1',
    projectId: 'p1',
    ip: '10.0.0.5',
    hostname: 'db-01',
    osName: 'centos',
    osVersion: '7.9',
    vcpu: 4,
    memGb: 8,
    appId: 'a1',
    appName: '核心系统',
    sources: ['ssh', 'agent'],
    flags: ['闲置'],
    roles: ['database'],
    fieldSources: { os_name: 'ssh', vcpu: 'agent' },
    updatedAt: '2026-12-18T00:00:00Z',
    ...overrides
  }
}

function makeDetail(): HostDetail {
  return {
    host: makeHost(),
    middleware: [
      {
        type: 'mysql',
        version: '8.0.36',
        instanceKey: 'pid:300',
        evidence: { processName: 'mysqld', ports: [3306] }
      }
    ],
    processes: [{ pid: 300, user: 'mysql', comm: 'mysqld', args: '/usr/sbin/mysqld' }],
    ports: [{ protocol: 'tcp', address: '0.0.0.0', port: 3306, process: 'mysqld', pid: 300 }],
    disks: [],
    partitions: []
  }
}

function mountView(role: Role = 'ENGINEER') {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ id: 'p1', role })])
  const wrapper = mount(InventoryView, {
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

describe('资源清单页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    route.query = {}
    hostApi.list.mockResolvedValue({ items: [makeHost()], total: 1, page: 1, size: 20 })
    hostApi.filters.mockResolvedValue({
      applications: [{ id: 'a1', name: '核心系统' }],
      sources: ['ssh', 'agent'],
      tags: ['闲置']
    })
    hostApi.detail.mockResolvedValue(makeDetail())
  })

  it('加载主机与筛选项，默认隐藏次要列', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    expect(hostApi.list).toHaveBeenCalledWith('p1', { page: 1, size: 20 })
    expect(hostApi.filters).toHaveBeenCalledWith('p1')
    expect(wrapper.text()).toContain('db-01')
    expect(wrapper.text()).toContain('10.0.0.5')
    expect(wrapper.text()).toContain('centos 7.9')
    expect(wrapper.text()).toContain('4C / 8GB')
    expect(wrapper.text()).toContain('数据库')
    expect(wrapper.text()).toContain('Agent')

    const header = wrapper.find('.el-table__header').text()
    expect(header).toContain('主机名')
    expect(header).toContain('IP')
    expect(header).toContain('操作系统')
    expect(header).toContain('标签')
    expect(header).not.toContain('应用')
    expect(header).not.toContain('更新时间')
  })

  it('列设置可显示默认隐藏的列', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await wrapper.find('button[title="列设置"]').trigger('click')
    await flushPromises()

    const group = wrapper.findAllComponents({ name: 'ElCheckboxGroup' })[0]
    expect(group).toBeTruthy()
    group.vm.$emit('update:modelValue', ['hostname', 'ip', 'os', 'spec', 'roles', 'sources', 'tags', 'app'])
    await flushPromises()

    expect(wrapper.find('.el-table__header').text()).toContain('应用')
  })

  it('按关键字、来源、应用与标签筛选并重置', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await wrapper.find('input[placeholder="主机名 / IP"]').setValue(' db ')
    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    selects[0].vm.$emit('update:modelValue', 'agent')
    selects[1].vm.$emit('update:modelValue', 'a1')
    selects[2].vm.$emit('update:modelValue', '闲置')
    await flushPromises()

    await button(wrapper, '查询').trigger('click')
    await flushPromises()

    expect(hostApi.list).toHaveBeenLastCalledWith('p1', {
      page: 1,
      size: 20,
      keyword: 'db',
      source: 'agent',
      appId: 'a1',
      tag: '闲置'
    })

    await button(wrapper, '重置').trigger('click')
    await flushPromises()
    expect(hostApi.list).toHaveBeenLastCalledWith('p1', { page: 1, size: 20 })
  })

  it('分页切换重新加载指定页', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost()], total: 2000, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()

    const pagination = wrapper.findComponent({ name: 'ElPagination' })
    pagination.vm.$emit('current-change', 2)
    await flushPromises()

    expect(hostApi.list).toHaveBeenLastCalledWith('p1', { page: 2, size: 20 })
  })

  it('点击详情跳转到独立资源详情页', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await button(wrapper, '详情').trigger('click')
    await flushPromises()

    expect(routerPush).toHaveBeenCalledWith({ name: 'discovery-inventory-detail', params: { id: 'h1' } })
  })

  it('空态与加载失败重试', async () => {
    hostApi.list.mockResolvedValueOnce({ items: [], total: 0, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('暂无主机')

    hostApi.list.mockRejectedValueOnce(new Error('boom'))
    const { wrapper: failed } = mountView()
    await flushPromises()
    expect(failed.text()).toContain('加载失败')
    hostApi.list.mockResolvedValue({ items: [makeHost()], total: 1, page: 1, size: 20 })
    await button(failed, '重试').trigger('click')
    await flushPromises()
    expect(failed.text()).toContain('db-01')
  })

  it('切换项目时重新加载主机与筛选项', async () => {
    const { wrapper, session } = mountView()
    await flushPromises()
    hostApi.list.mockClear()
    hostApi.filters.mockClear()

    session.setProjects([makeProject({ id: 'p2', role: 'ENGINEER' })])
    await flushPromises()

    expect(hostApi.list).toHaveBeenCalledWith('p2', { page: 1, size: 20 })
    expect(hostApi.filters).toHaveBeenCalledWith('p2')
    expect(wrapper.exists()).toBe(true)
  })

  it('导入清单按钮按 TASK 权限置灰并打开导入弹窗', async () => {
    const { wrapper } = mountView('ENGINEER')
    await flushPromises()

    await button(wrapper, '导入清单').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent(ImportInventoryDialog).props('modelValue')).toBe(true)

    const denied = mountView('PM')
    await flushPromises()
    const deniedButton = button(denied.wrapper, '导入清单')
    expect(deniedButton.attributes('disabled')).toBeDefined()
    expect(deniedButton.attributes('title')).toBe(DENIED_TITLE)
  })

  it('通过导入查询参数直接打开导入弹窗并清理参数', async () => {
    route.query = { import: '1' }
    const { wrapper } = mountView('ENGINEER')
    await flushPromises()

    expect(wrapper.findComponent(ImportInventoryDialog).props('modelValue')).toBe(true)
    expect(routerReplace).toHaveBeenCalledWith({ query: {} })
  })
})
