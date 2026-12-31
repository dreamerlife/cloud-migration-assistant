import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { vPerm } from '@/directives/perm'
import type { HostDetail } from '@/api/hosts'

const hostApi = vi.hoisted(() => ({ list: vi.fn(), detail: vi.fn(), filters: vi.fn(), metrics: vi.fn() }))
const routerPush = vi.hoisted(() => vi.fn())
const route = vi.hoisted(() => ({ params: { id: 'h1' } as Record<string, string> }))
const setOption = vi.hoisted(() => vi.fn())
const init = vi.hoisted(() => vi.fn(() => ({ setOption, resize: vi.fn(), dispose: vi.fn() })))

vi.mock('echarts/core', () => ({ init, use: vi.fn() }))

vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ push: routerPush })
}))

vi.mock('@/api/hosts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/hosts')>()
  return { ...actual, hostApi }
})

import DetailView from './HostDetail.vue'
import { useSession } from '@/stores/session'

function makeDetail(overrides: Partial<HostDetail> = {}): HostDetail {
  return {
    host: {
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
      updatedAt: '2026-12-18T00:00:00Z'
    },
    middleware: [
      {
        type: 'mysql',
        version: '8.0.36',
        instanceKey: 'pid:300',
        evidence: { processName: 'mysqld', ports: [3306] }
      }
    ],
    processes: [
      { pid: 300, user: 'mysql', comm: 'mysqld', args: '/usr/sbin/mysqld' },
      { pid: 400, user: 'root', comm: 'sshd', args: '/usr/sbin/sshd -D' }
    ],
    ports: [
      { protocol: 'tcp', address: '0.0.0.0', port: 3306, process: 'mysqld', pid: 300 },
      { protocol: 'udp', address: '127.0.0.53', port: 53, process: 'systemd-resolved', pid: 200 }
    ],
    disks: [
      {
        name: 'sda',
        type: 'disk',
        model: 'Virtual Disk',
        sizeBytes: 42949672960,
        rotational: true,
        mountpoint: null
      },
      { name: 'nvme0n1', type: 'disk', model: null, sizeBytes: 1073741824, rotational: false, mountpoint: '/' }
    ],
    partitions: [
      {
        device: '/dev/sda2',
        mountpoint: '/',
        fstype: 'xfs',
        sizeBytes: 41875931136,
        usedBytes: 10485760000,
        availableBytes: 31390171136
      }
    ],
    ...overrides
  }
}

function mountView(projectId: string | null = 'p1') {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects(projectId ? [makeProject({ id: projectId, roles: ['ENGINEER'] })] : [])
  const wrapper = mount(DetailView, {
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

async function openTab(wrapper: VueWrapper, label: string) {
  const tab = wrapper.findAll('.el-tabs__item').find((item) => item.text().includes(label))
  if (!tab) throw new Error(`未找到页签：${label}`)
  await tab.trigger('click')
  await flushPromises()
}

describe('资源详情页', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    route.params.id = 'h1'
    hostApi.detail.mockResolvedValue(makeDetail())
    hostApi.metrics.mockResolvedValue({
      hostId: 'h1',
      days: 14,
      from: '2026-12-07T00:00:00Z',
      to: '2026-12-21T00:00:00Z',
      series: [
        { metric: 'cpu', points: [{ ts: '2026-12-20T10:00:00Z', avg: 10, max: 12 }] },
        { metric: 'mem', points: [] }
      ],
      stats: [{ metric: 'cpu', windowDays: 14, avg: 10, p95: 10, peak: 12 }],
      gaps: [{ startTs: '2026-12-20T10:05:00Z', endTs: '2026-12-20T12:05:00Z' }]
    })
  })

  it('概览展示云侧公网 IP 完整列表', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({ ...detail, host: { ...detail.host, publicIps: ['47.1.2.3', '47.1.2.4'] } })
    const { wrapper } = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('公网 IP')
    expect(wrapper.text()).toContain('47.1.2.3、47.1.2.4')
  })

  it('Agent 主机展示控制入口和采样异常信息', async () => {
    hostApi.detail.mockResolvedValue({ ...makeDetail(), sampling: {
      status: 'stopped', method: 'winrm', failureCount: 3, failureReason: 'connect_timeout', stopReason: 'agent_takeover'
    } })
    const { wrapper } = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('Agent 控制')
    await openTab(wrapper, '性能曲线')
    expect(wrapper.text()).toContain('连接超时')
    expect(wrapper.text()).toContain('Agent 接管')
    expect(wrapper.text()).toContain('失败次数')
  })

  it('Agent 当前状态为已卸载时禁用控制入口并显示状态，保留历史来源', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({
      ...detail,
      host: { ...detail.host, agentStatus: 'uninstalled', sources: ['ssh', 'agent'] }
    })
    const { wrapper } = mountView()
    await flushPromises()

    const control = button(wrapper, 'Agent 控制')
    expect(control.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('Agent 状态')
    expect(wrapper.text()).toContain('已卸载')
    expect(wrapper.text()).toContain('SSH')
    expect(wrapper.text()).toContain('Agent')
    expect(wrapper.findAllComponents({ name: 'ElTooltip' }).some(t => t.props('content') === 'Agent 已卸载')).toBe(true)
  })

  it('Agent 当前状态为已停止时禁用控制入口并提示重启', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({
      ...detail,
      host: { ...detail.host, agentStatus: 'stopped', sources: ['ssh', 'agent'] }
    })
    const { wrapper } = mountView()
    await flushPromises()

    expect(button(wrapper, 'Agent 控制').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('已停止')
    expect(wrapper.findAllComponents({ name: 'ElTooltip' })
      .some(t => String(t.props('content')).includes('Agent 已停止'))).toBe(true)
  })

  it('Agent 已安装时展示控制入口与状态', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({
      ...detail,
      host: { ...detail.host, agentStatus: 'installed', sources: ['ssh', 'agent'] }
    })
    const { wrapper } = mountView()
    await flushPromises()

    expect(button(wrapper, 'Agent 控制').attributes('disabled')).toBeUndefined()
    expect(wrapper.text()).toContain('已安装')
  })

  it('详情独立展示云主机运行状态、采集时间与 Agent 状态', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({
      ...detail,
      host: { ...detail.host, powerStatus: 'starting', powerStatusAt: '2026-12-17T09:00:00Z', agentStatus: 'stopped' }
    })
    const { wrapper } = mountView()
    await flushPromises()
    for (const text of ['运行状态', '启动中', '云端采集时间', '2026-12-17', 'Agent 状态', '已停止']) {
      expect(wrapper.text()).toContain(text)
    }
  })

  it('无 Agent 记录显示未安装，不展示控制入口', async () => {
    const detail = makeDetail()
    hostApi.detail.mockResolvedValue({
      ...detail,
      host: { ...detail.host, agentStatus: null, sources: ['ssh'] }
    })
    const { wrapper } = mountView()
    await flushPromises()

    expect(wrapper.findAll('button').some(b => b.text().includes('Agent 控制'))).toBe(false)
    expect(wrapper.text()).toContain('Agent 状态')
    expect(wrapper.text()).toContain('未安装')
    expect(wrapper.text()).toContain('运行状态')
    expect(wrapper.text()).not.toContain('已关机')
    expect(wrapper.text()).toContain('SSH')
  })

  it('按路由参数加载主机详情并展示概览、字段来源与页签', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    expect(hostApi.detail).toHaveBeenCalledWith('p1', 'h1')
    const text = wrapper.text()
    expect(text).toContain('db-01')
    expect(text).toContain('10.0.0.5')
    expect(text).toContain('centos 7.9')
    expect(text).toContain('4C / 8GB')
    expect(text).toContain('核心系统')
    expect(text).toContain('数据库')
    expect(text).toContain('SSH')
    expect(text).toContain('Agent')
    expect(text).toContain('闲置')
    expect(text).toContain('字段来源')
    expect(text).toContain('操作系统')
    expect(text).toContain('vCPU')
    expect(text).toContain('中间件与数据库 (1)')
    expect(text).toContain('进程列表 (2)')
    expect(text).toContain('监听端口 (2)')
    expect(text).toContain('磁盘与分区 (3)')
  })

  it('性能曲线页签加载 14 天数据并展示统计值', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await openTab(wrapper, '性能曲线')
    expect(hostApi.metrics).toHaveBeenCalledWith('p1', 'h1', { days: 14 })
    const text = wrapper.text()
    expect(text).toContain('CPU (%)')
    expect(text).toContain('CPU 均值 10% · P95 10% · 峰值 12%')
    expect(setOption).toHaveBeenCalled()
  })

  it('中间件页签展示类型、版本与端口', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await openTab(wrapper, '中间件与数据库')
    const text = wrapper.text()
    expect(text).toContain('MySQL')
    expect(text).toContain('8.0.36')
    expect(text).toContain('3306')
  })

  it('进程列表支持按进程名、参数与用户筛选', async () => {
    const { wrapper } = mountView()
    await flushPromises()
    await openTab(wrapper, '进程列表')

    const input = wrapper.find('input[placeholder="进程名 / 参数 / 用户"]')
    await input.setValue('sshd')
    await flushPromises()
    expect(wrapper.text()).toContain('/usr/sbin/sshd -D')
    expect(wrapper.text()).not.toContain('/usr/sbin/mysqld')

    await input.setValue('mysql')
    await flushPromises()
    expect(wrapper.text()).toContain('/usr/sbin/mysqld')
    expect(wrapper.text()).not.toContain('/usr/sbin/sshd -D')
  })

  it('磁盘与分区页签展示磁盘、分区容量与介质', async () => {
    const { wrapper } = mountView()
    await flushPromises()
    await openTab(wrapper, '磁盘与分区')

    const text = wrapper.text()
    expect(text).toContain('磁盘 (2)')
    expect(text).toContain('分区 (1)')
    expect(text).toContain('sda')
    expect(text).toContain('Virtual Disk')
    expect(text).toContain('40 GB')
    expect(text).toContain('机械')
    expect(text).toContain('nvme0n1')
    expect(text).toContain('1 GB')
    expect(text).toContain('SSD')
    expect(text).toContain('/dev/sda2')
    expect(text).toContain('xfs')
    expect(text).toContain('39 GB')
    expect(text).toContain('9.8 GB')
    expect(text).toContain('29.2 GB')
  })

  it('监听端口支持按协议与关键字筛选', async () => {
    const { wrapper } = mountView()
    await flushPromises()
    await openTab(wrapper, '监听端口')

    const select = wrapper.findComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 'udp')
    await flushPromises()
    expect(wrapper.text()).toContain('127.0.0.53')
    expect(wrapper.text()).not.toContain('0.0.0.0')

    select.vm.$emit('update:modelValue', '')
    await flushPromises()
    const input = wrapper.find('input[placeholder="地址 / 端口 / 进程"]')
    await input.setValue('3306')
    await flushPromises()
    expect(wrapper.text()).toContain('0.0.0.0')
    expect(wrapper.text()).not.toContain('127.0.0.53')
  })

  it('返回按钮回到资源清单，刷新重新加载详情', async () => {
    const { wrapper } = mountView()
    await flushPromises()

    await wrapper.find('button[aria-label="返回资源清单"]').trigger('click')
    expect(routerPush).toHaveBeenCalledWith({ name: 'discovery-inventory' })

    hostApi.detail.mockClear()
    await button(wrapper, '刷新').trigger('click')
    await flushPromises()
    expect(hostApi.detail).toHaveBeenCalledWith('p1', 'h1')
  })

  it('加载失败显示错误与重试，重试成功后恢复内容', async () => {
    hostApi.detail.mockRejectedValueOnce(new Error('boom'))
    const { wrapper } = mountView()
    await flushPromises()
    expect(wrapper.text()).toContain('加载失败')

    hostApi.detail.mockResolvedValueOnce(makeDetail())
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('db-01')
    expect(wrapper.text()).not.toContain('加载失败')
  })

  it('空数据展示空态与零计数', async () => {
    hostApi.detail.mockResolvedValue(
      makeDetail({
        middleware: [],
        processes: [],
        ports: [],
        disks: [],
        partitions: [],
        host: {
          ...makeDetail().host,
          hostname: null,
          ip: null,
          roles: [],
          sources: [],
          flags: [],
          fieldSources: {},
          appName: null
        }
      })
    )
    const { wrapper } = mountView()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('资源详情')
    expect(text).toContain('中间件与数据库 (0)')
    expect(text).toContain('进程列表 (0)')
    expect(text).toContain('监听端口 (0)')
    expect(text).toContain('磁盘与分区 (0)')
    expect(text).toContain('暂无数据')
  })

  it('缺少项目或路由参数时不请求详情', async () => {
    const { wrapper } = mountView(null)
    await flushPromises()
    expect(hostApi.detail).not.toHaveBeenCalled()

    route.params.id = ''
    const { wrapper: noId } = mountView('p1')
    await flushPromises()
    expect(hostApi.detail).not.toHaveBeenCalled()
    expect(noId.text()).toContain('资源详情')
    expect(wrapper.exists()).toBe(true)
  })

  it('切换项目时重新加载当前主机详情', async () => {
    const { wrapper, session } = mountView()
    await flushPromises()
    hostApi.detail.mockClear()

    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    await flushPromises()
    expect(hostApi.detail).toHaveBeenCalledWith('p2', 'h1')
    expect(wrapper.exists()).toBe(true)
  })
})
