import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { HostDetail, HostSummary } from '@/api/hosts'
import type { CloudResource } from '@/api/cloudSync'

const agentApi = vi.hoisted(() => ({ control: vi.fn(), controlStatus: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())
vi.mock('@/api/agents', () => ({ agentApi }))
vi.mock('element-plus/es/components/message-box/index', () => ({ ElMessageBox: { confirm } }))
const hostApi = vi.hoisted(() => ({ list: vi.fn(), detail: vi.fn(), filters: vi.fn(), sudoers: vi.fn() }))
const cloudSyncApi = vi.hoisted(() => ({ listResources: vi.fn(), listSupplements: vi.fn(), trigger: vi.fn() }))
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

vi.mock('@/api/cloudSync', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/cloudSync')>()
  return { ...actual, cloudSyncApi }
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
    powerStatus: 'running',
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
  session.setProjects([makeProject({ id: 'p1', roles: [role] })])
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

function makeBucket(
  overrides: Partial<CloudResource> & { payload?: Record<string, unknown> } = {}
): CloudResource {
  const { payload, ...rest } = overrides
  const data = payload ?? {
    provider: 'ctyun',
    name: 'ctyun-bucket',
    region: '200000002401',
    location: '长沙42',
    storage_class: 'STANDARD',
    created_at: '2026-12-20T01:00:00Z',
    notes: ['对象数与容量未采集，需客户导入补齐']
  }
  return {
    id: 'b1',
    provider: 'ctyun',
    region: '200000002401',
    resourceKind: 'bucket',
    resourceId: 'ctyun-bucket',
    name: 'ctyun-bucket',
    payloadJson: JSON.stringify(data),
    syncedAt: '2026-12-20T01:00:00Z',
    ...rest
  }
}

function tab(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('.el-tabs__item').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到页签：${text}`)
  return found
}

describe('资源清单页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    sessionStorage.clear()
    route.query = {}
    cloudSyncApi.listResources.mockResolvedValue([])
    hostApi.list.mockResolvedValue({ items: [makeHost()], total: 1, page: 1, size: 20 })
    hostApi.filters.mockResolvedValue({
      applications: [{ id: 'a1', name: '核心系统' }],
      sources: ['ssh', 'agent'],
      tags: ['闲置']
    })
    hostApi.detail.mockResolvedValue(makeDetail())
  })

  it.each([
    ['停止采集', 'stop', 'completed', '执行成功'],
    ['卸载 Agent', 'uninstall', 'failed', '服务移除失败'],
    ['卸载 Agent', 'uninstall', 'expired', '已过期']
  ])('Agent %s 回执 %s %s', async (label, action, status, expected) => {
    confirm.mockResolvedValue(true)
    agentApi.control.mockResolvedValue({ action, controlId: 'c', status: 'issued' })
    let reply!: (data: object) => void
    agentApi.controlStatus.mockReturnValue(new Promise(resolve => { reply = resolve }))
    const { wrapper } = mountView()
    await flushPromises()
    await button(wrapper, 'Agent').trigger('click')
    await flushPromises()
    await button(wrapper, label).trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('等待确认')
    expect(agentApi.control).toHaveBeenCalledWith('p1', 'h1', action)
    expect(agentApi.controlStatus).toHaveBeenCalledWith('p1', 'c')
    reply({ action, status, error: status === 'failed' ? expected : null })
    await flushPromises()
    expect(wrapper.text()).toContain(expected)
    wrapper.unmount()
  })

  it('非交付工程师没有控制入口', async () => {
    const { wrapper } = mountView('PM')
    await flushPromises()
    expect(wrapper.findAll('button').some(b => b.text() === 'Agent')).toBe(false)
  })

  it('Agent 当前状态为 installed 时保留控制入口，来源列仍展示历史来源', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost({ agentStatus: 'installed', sources: ['ssh', 'agent'] })], total: 1, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()

    const agent = wrapper.findAll('button').find(b => b.text() === 'Agent')
    expect(agent).toBeTruthy()
    expect(agent?.attributes('disabled')).toBeUndefined()
    expect(wrapper.text()).toContain('SSH')
    expect(wrapper.text()).toContain('Agent')
  })

  it('Agent 已卸载时禁用控制入口并提示，历史来源仍保留 Agent', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost({ agentStatus: 'uninstalled', sources: ['ssh', 'agent'] })], total: 1, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()

    const agent = wrapper.findAll('button').find(b => b.text() === 'Agent')
    expect(agent?.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('SSH')
    expect(wrapper.text()).toContain('Agent')
    expect(wrapper.text()).toContain('已卸载')
    expect(wrapper.findAllComponents({ name: 'ElTooltip' }).some(t => t.props('content') === 'Agent 已卸载')).toBe(true)
  })

  it('Agent 已停止时禁用控制入口并提示重启，历史来源仍保留 Agent', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost({ agentStatus: 'stopped', sources: ['ssh', 'agent'] })], total: 1, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()

    const agent = wrapper.findAll('button').find(b => b.text() === 'Agent')
    expect(agent?.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('已停止')
    expect(wrapper.text()).toContain('SSH')
    expect(wrapper.findAllComponents({ name: 'ElTooltip' })
      .some(t => String(t.props('content')).includes('Agent 已停止'))).toBe(true)
  })

  it('无 Agent 记录的主机不显示控制入口', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost({ agentStatus: null, sources: ['ssh'] })], total: 1, page: 1, size: 20 })
    const { wrapper } = mountView()
    await flushPromises()

    expect(wrapper.findAll('button').some(b => b.text() === 'Agent')).toBe(false)
    expect(wrapper.text()).toContain('SSH')
    expect(wrapper.text()).not.toContain('已卸载')
    expect(wrapper.text()).not.toContain('已停止')
  })

  it('六类云资源逐类查询并展示详情，异常可重试', async () => {
    cloudSyncApi.listResources.mockResolvedValue([{ id: 'd', name: '示例资源', payloadJson: '{"size_gb":42}' }])
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '云资源').trigger('click')
    await flushPromises()
    const panel = wrapper.getComponent({ name: 'CloudResourcesPanel' })
    for (const kind of ['disk', 'vpc', 'subnet', 'security_group', 'load_balancer', 'eip']) {
      panel.findAllComponents({ name: 'ElSelect' })[0].vm.$emit('update:modelValue', kind)
      await flushPromises()
      expect(cloudSyncApi.listResources).toHaveBeenLastCalledWith('p1', expect.objectContaining({ resourceKind: kind }))
      expect(panel.text()).toContain('示例资源')
    }
    cloudSyncApi.listResources.mockRejectedValueOnce(new Error('offline'))
    await panel.findAll('button').find(b => b.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(panel.text()).toContain('云资源加载失败')
    await panel.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    await flushPromises()
    await panel.findAll('button').find(b => b.text() === '详情')!.trigger('click')
    await flushPromises()
    const dialog = panel.getComponent({ name: 'ElDialog' })
    expect(dialog.props('modelValue')).toBe(true)
    expect(document.body.querySelector('.resource-detail')?.textContent).toContain('42')
    dialog.vm.$emit('close')
    await flushPromises()
    expect(document.body.querySelector('.resource-detail')?.textContent).toContain('42')
    dialog.vm.$emit('closed')
    await flushPromises()
    expect(document.body.querySelector('.resource-detail')).toBeNull()
    wrapper.unmount()
  })

  it('云资源地域按厂商区分同码，中文与编码都可搜索', async () => {
    cloudSyncApi.listResources.mockResolvedValue([
      { id: 'a', name: '资源甲', provider: 'aliyun', region: 'ap-southeast-1' },
      { id: 'b', name: '资源乙', provider: 'huawei', region: 'ap-southeast-1' }
    ])
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '云资源').trigger('click')
    await flushPromises()
    const panel = wrapper.getComponent({ name: 'CloudResourcesPanel' })
    const input = panel.get('input[placeholder="名称、资源 ID 或地域"]')
    await input.setValue('香港')
    expect(panel.text()).toContain('资源乙')
    expect(panel.text()).not.toContain('资源甲')
    await input.setValue('ap-southeast-1')
    expect(panel.text()).toContain('资源甲')
    panel.findAllComponents({ name: 'ElSelect' })[2].vm.$emit('update:modelValue', 'aliyun:ap-southeast-1')
    await flushPromises()
    expect(panel.text()).toContain('新加坡')
    expect(panel.text()).not.toContain('资源乙')
  })

  it('IP 列主从展示云侧公网地址，多个显示 +N', async () => {
    hostApi.list.mockResolvedValue({
      items: [
        makeHost({ publicIps: ['47.1.2.3', '47.1.2.4'] }),
        makeHost({ id: 'h2', ip: '10.0.0.6', hostname: 'db-02', publicIps: ['47.5.6.7'] }),
        makeHost({ id: 'h3', ip: '10.0.0.7', hostname: 'db-03' })
      ],
      total: 3, page: 1, size: 20
    })
    const { wrapper } = mountView()
    await flushPromises()
    const text = wrapper.text()
    expect(text).toContain('公网 47.1.2.3 +1')
    expect(text).toContain('公网 47.5.6.7')
    expect(text.match(/公网 /g)?.length).toBe(2)
    expect(wrapper.findAllComponents({ name: 'ElTooltip' })
      .some((t) => t.props('content') === '47.1.2.3、47.1.2.4')).toBe(true)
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
    expect(header).toContain('运行状态')
    expect(header).toContain('Agent 状态')
    expect(wrapper.get('.el-table__body').text()).toContain('运行中')
    expect(wrapper.get('.el-table__body').text()).toContain('已安装')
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
    const defaults = group.props('modelValue') as string[]
    for (const key of ['powerStatus', 'agentStatus']) {
      group.vm.$emit('update:modelValue', defaults.filter(name => name !== key))
      await flushPromises()
      const header = wrapper.get('.el-table__header').text()
      expect(header.includes('运行状态')).toBe(key !== 'powerStatus')
      expect(header.includes('Agent 状态')).toBe(key !== 'agentStatus')
    }
    group.vm.$emit('update:modelValue', defaults)
    await flushPromises()
    expect(wrapper.get('.el-table__header').text()).toContain('Agent 状态')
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
    selects[3].vm.$emit('update:modelValue', 'stopped')
    selects[4].vm.$emit('update:modelValue', 'none')
    await flushPromises()

    await button(wrapper, '查询').trigger('click')
    await flushPromises()

    expect(hostApi.list).toHaveBeenLastCalledWith('p1', {
      page: 1,
      size: 20,
      keyword: 'db',
      source: 'agent',
      appId: 'a1',
      tag: '闲置',
      powerStatus: 'stopped',
      agentStatus: 'none'
    })

    await button(wrapper, '重置').trigger('click')
    await flushPromises()
    expect(hostApi.list).toHaveBeenLastCalledWith('p1', { page: 1, size: 20 })
  })

  it('筛选状态保持到下一页，重置回第一页', async () => {
    hostApi.list.mockResolvedValue({ items: [makeHost({ powerStatus: 'stopped', agentStatus: 'stopped' })], total: 45 })
    const { wrapper } = mountView()
    await flushPromises()
    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    selects.find(s => s.props('placeholder') === '运行状态')?.vm.$emit('update:modelValue', 'stopped')
    selects.find(s => s.props('placeholder') === 'Agent 状态')?.vm.$emit('update:modelValue', 'stopped')
    await button(wrapper, '查询').trigger('click')
    await flushPromises()
    wrapper.getComponent({ name: 'ElPagination' }).vm.$emit('current-change', 2)
    await flushPromises()
    expect(hostApi.list).toHaveBeenLastCalledWith('p1', { page: 2, size: 20, powerStatus: 'stopped', agentStatus: 'stopped' })
    const body = wrapper.get('.el-table__body').text()
    expect(body).toContain('已关机')
    expect(body.match(/已停止/g)).toHaveLength(1)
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

    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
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

  it('对象存储页签展示云 API 同步与客户导入的桶信息', async () => {
    cloudSyncApi.listResources.mockResolvedValue([
      makeBucket(),
      makeBucket({
        id: 'b2',
        provider: 'aliyun',
        region: 'cn-hangzhou',
        resourceId: 'import-bucket',
        name: 'import-bucket',
        payload: {
          source: 'customer_import',
          name: 'import-bucket',
          object_count: 1200,
          size_bytes: 5368709120,
          storage_class: 'STANDARD_IA'
        }
      })
    ])
    const { wrapper } = mountView()
    await flushPromises()
    expect(cloudSyncApi.listResources).not.toHaveBeenCalled()

    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()

    expect(cloudSyncApi.listResources).toHaveBeenCalledWith('p1', { resourceKind: 'bucket' })
    expect(wrapper.text()).toContain('ctyun-bucket')
    expect(wrapper.text()).toContain('天翼云')
    expect(wrapper.text()).toContain('长沙42')
    expect(wrapper.text()).toContain('杭州')
    expect(wrapper.text()).not.toContain('200000002401')
    expect(wrapper.get('[title="200000002401"]').text()).toBe('长沙42')
    expect(wrapper.text()).toContain('客户导入')
    expect(wrapper.text()).toContain('云 API 同步')
    expect(wrapper.text()).toContain('1,200')
    expect(wrapper.text()).toContain('5.00 GB')
    const header = wrapper.findAll('.el-table__header')[1].text()
    expect(header).toContain('桶名')
    expect(header).toContain('对象数')
    expect(header).not.toContain('存储类型')
    expect(header).not.toContain('创建时间')
    expect(header).not.toContain('说明')
    expect(wrapper.text()).not.toContain('对象数与容量未采集，需客户导入补齐')

    await wrapper.find('button[title="列设置"]').trigger('click')
    await flushPromises()
    const bucketGroup = wrapper.findAllComponents({ name: 'ElCheckboxGroup' }).at(-1)
    expect(bucketGroup).toBeTruthy()
    bucketGroup!.vm.$emit(
      'update:modelValue',
      ['name', 'provider', 'region', 'storageClass', 'objectCount', 'sizeBytes', 'source', 'createdAt', 'notes']
    )
    await flushPromises()
    const expanded = wrapper.findAll('.el-table__header')[1].text()
    expect(expanded).toContain('存储类型')
    expect(expanded).toContain('创建时间')
    expect(expanded).toContain('说明')
    expect(wrapper.text()).toContain('对象数与容量未采集，需客户导入补齐')
  })

  it('对象存储区分真实 0 与未采集并忽略零值创建时间', async () => {
    cloudSyncApi.listResources.mockResolvedValue([
      makeBucket({
        payload: {
          provider: 'aliyun',
          name: 'zero-bucket',
          region: 'cn-hangzhou',
          object_count: 0,
          size_bytes: 0,
          created_at: '0001-01-01T00:00:00Z'
        }
      })
    ])
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()
    await wrapper.find('button[title="列设置"]').trigger('click')
    await flushPromises()
    const group = wrapper.findAllComponents({ name: 'ElCheckboxGroup' }).at(-1)
    group!.vm.$emit('update:modelValue', ['name', 'objectCount', 'sizeBytes', 'createdAt'])
    await flushPromises()

    const table = wrapper.findAll('.el-table')[1]
    const cells = table.findAll('td').map((cell) => cell.text())
    expect(cells).toContain('0')
    expect(cells).toContain('0 B')
    expect(cells).toContain('—')
    expect(table.text()).not.toContain('0001-01-01')
  })

  it('对象存储支持按厂商和关键字筛选', async () => {
    cloudSyncApi.listResources.mockResolvedValue([
      makeBucket(),
      makeBucket({
        id: 'b2',
        provider: 'aliyun',
        region: 'cn-hangzhou',
        resourceId: 'ali-oss',
        name: 'ali-oss',
        payload: {
          provider: 'aliyun',
          name: 'ali-oss',
          region: 'cn-hangzhou',
          object_count: 10,
          size_bytes: 2048,
          storage_class: 'STANDARD'
        }
      })
    ])
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()

    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    const providerSelect = selects[selects.length - 1]
    providerSelect.vm.$emit('update:modelValue', 'aliyun')
    await flushPromises()
    expect(wrapper.text()).toContain('ali-oss')
    expect(wrapper.text()).not.toContain('ctyun-bucket')

    providerSelect.vm.$emit('update:modelValue', '')
    await wrapper.find('input[placeholder="桶名 / 地域"]').setValue('长沙')
    await flushPromises()
    expect(wrapper.text()).toContain('ctyun-bucket')
    expect(wrapper.text()).not.toContain('ali-oss')
  })

  it('对象存储加载失败重试与空态', async () => {
    cloudSyncApi.listResources.mockRejectedValueOnce(new Error('boom'))
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('对象存储数据加载失败')

    cloudSyncApi.listResources.mockResolvedValueOnce([])
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('暂无对象存储桶')
  })

  it('客户角色未定版不显示对象存储页签，定版后可见', async () => {
    const { wrapper, session } = mountView('CUSTOMER')
    await flushPromises()
    expect(wrapper.findAll('.el-tabs__item').map((item) => item.text()).join('|')).not.toContain('对象存储')
    expect(cloudSyncApi.listResources).not.toHaveBeenCalled()

    session.hasFrozenVersion = true
    await flushPromises()
    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()
    expect(cloudSyncApi.listResources).toHaveBeenCalledWith('p1', { resourceKind: 'bucket' })
  })

  it('导入清单应用后刷新已加载的对象存储列表', async () => {
    cloudSyncApi.listResources.mockResolvedValue([makeBucket()])
    const { wrapper } = mountView()
    await flushPromises()
    await tab(wrapper, '对象存储').trigger('click')
    await flushPromises()
    expect(cloudSyncApi.listResources).toHaveBeenCalledTimes(1)

    wrapper.findComponent(ImportInventoryDialog).vm.$emit('applied', {})
    await flushPromises()
    expect(cloudSyncApi.listResources).toHaveBeenCalledTimes(2)
  })

  it('通过导入查询参数直接打开导入弹窗并清理参数', async () => {
    route.query = { import: '1' }
    const { wrapper } = mountView('ENGINEER')
    await flushPromises()

    expect(wrapper.findComponent(ImportInventoryDialog).props('modelValue')).toBe(true)
    expect(routerReplace).toHaveBeenCalledWith({ query: {} })
  })
})
