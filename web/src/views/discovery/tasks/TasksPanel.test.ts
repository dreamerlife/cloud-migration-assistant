import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { NodeInfo } from '@/api/nodes'
import type { CollectTask } from '@/api/collectTasks'

const nodeApi = vi.hoisted(() => ({ list: vi.fn() }))
vi.mock('@/api/agents', () => ({
  agentApi: { installInfo: vi.fn().mockResolvedValue({ serverAddr: '', insecure: false }) }
}))
const hostApi = vi.hoisted(() => ({
  list: vi.fn(),
  detail: vi.fn(),
  filters: vi.fn(),
  sudoers: vi.fn()
}))
const taskApi = vi.hoisted(() => ({
  list: vi.fn(),
  detail: vi.fn(),
  create: vi.fn(),
  retry: vi.fn(),
  cancel: vi.fn(),
  remove: vi.fn(),
  stopSampling: vi.fn(),
  sampling: vi.fn()
}))
const cloudSyncApi = vi.hoisted(() => ({
  trigger: vi.fn(),
  listResources: vi.fn(),
  listSupplements: vi.fn()
}))
const credentialApi = vi.hoisted(() => ({ list: vi.fn(), save: vi.fn(), remove: vi.fn() }))
const stream = vi.hoisted(() => ({ subscribeCollectTaskStream: vi.fn() }))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())

vi.mock('@/api/nodes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/nodes')>()
  return { ...actual, nodeApi }
})
vi.mock('@/api/hosts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/hosts')>()
  return { ...actual, hostApi }
})
vi.mock('@/api/collectTasks', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/collectTasks')>()
  return { ...actual, taskApi }
})
vi.mock('@/api/cloudSync', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/cloudSync')>()
  return { ...actual, cloudSyncApi }
})
vi.mock('@/api/credentials', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/credentials')>()
  return { ...actual, credentialApi }
})
vi.mock('@/api/stream', () => stream)
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))
vi.mock('element-plus/es/components/message-box/index', () => ({ ElMessageBox: { confirm } }))

import TasksPanel from './TasksPanel.vue'
import CloudResyncDialog from './CloudResyncDialog.vue'
import CredentialDialog from './CredentialDialog.vue'
import CloudSupplementsDialog from './CloudSupplementsDialog.vue'
import SudoersDialog from './SudoersDialog.vue'
import TaskFormDialog from './TaskFormDialog.vue'
import { useSession } from '@/stores/session'

function makeNode(overrides: Partial<NodeInfo> = {}): NodeInfo {
  return {
    id: 'n1',
    projectId: 'p1',
    mode: 'collect',
    name: '采集节点-1',
    version: '1.0.0',
    online: true,
    lastSeen: '2026-12-17T00:00:00Z',
    registeredAt: '2026-12-16T00:00:00Z',
    certExpiresAt: '2027-12-16T00:00:00Z',
    lastSeq: 1,
    revoked: false,
    ...overrides
  }
}

function makeTask(overrides: Partial<CollectTask> = {}): CollectTask {
  return {
    id: 't1',
    projectId: 'p1',
    nodeId: 'n1',
    name: '生产采集',
    method: 'ssh',
    targets: ['10.0.0.1', '10.0.0.2'],
    options: { credentialAlias: 'prod-ssh', jumpHosts: [], items: ['system'], perfDays: 7, concurrency: 50 },
    status: 'running',
    percent: 50,
    failures: [],
    createdBy: 'u1',
    retryOf: null,
    createdAt: '2026-12-17T00:00:00Z',
    updatedAt: '2026-12-17T00:00:00Z',
    startedAt: '2026-12-17T00:00:00Z',
    finishedAt: null,
    ...overrides
  }
}

let pushed: ((tasks: CollectTask[]) => void) | null = null
let stopStream: ReturnType<typeof vi.fn>

function mountPanel(role: Role = 'ENGINEER', archived = false) {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ id: 'p1', roles: [role], status: archived ? 'archived' : 'active' })])
  const wrapper = mount(TasksPanel, {
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

function screenText(wrapper: VueWrapper): string {
  return wrapper.text() + (document.body.textContent ?? '')
}

describe('采集任务面板', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    pushed = null
    stopStream = vi.fn()
    stream.subscribeCollectTaskStream.mockImplementation(
      (_projectId: string, onTasks: (tasks: CollectTask[]) => void) => {
        pushed = onTasks
        return stopStream
      }
    )
    nodeApi.list.mockResolvedValue([makeNode()])
    credentialApi.list.mockResolvedValue([])
    hostApi.sudoers.mockResolvedValue('Cmnd_Alias CMA_READONLY = /usr/sbin/ss -tunap\n')
    cloudSyncApi.listSupplements.mockResolvedValue([])
    taskApi.list.mockResolvedValue({ items: [makeTask()], total: 1, page: 1, size: 20 })
    taskApi.detail.mockResolvedValue(makeTask())
    taskApi.create.mockResolvedValue(makeTask({ id: 't-new', name: '新任务', status: 'pending', percent: 0 }))
    taskApi.retry.mockResolvedValue(makeTask({ id: 't-retry', status: 'pending', percent: 0 }))
    taskApi.cancel.mockResolvedValue(makeTask({ status: 'cancelled', percent: 50 }))
    taskApi.remove.mockResolvedValue(undefined)
    confirm.mockResolvedValue({})
  })

  it('加载任务与节点并订阅任务进度推送', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()

    expect(taskApi.list).toHaveBeenCalledWith('p1', { page: 1, size: 20 })
    expect(nodeApi.list).toHaveBeenCalledWith('p1')
    expect(stream.subscribeCollectTaskStream).toHaveBeenCalledWith('p1', expect.any(Function), expect.any(Object))
    expect(wrapper.text()).toContain('生产采集')
    expect(wrapper.text()).toContain('进行中')
    expect(wrapper.text()).toContain('采集节点-1')
    expect(wrapper.text()).toContain('50%')
    expect(wrapper.text()).not.toContain('创建时间')
  })

  function cloudTask(overrides: Partial<CollectTask> = {}) {
    const task = makeTask({
      method: 'cloud_api', status: 'completed', percent: 100,
      targets: ['aliyun:cn-beijing', 'aliyun:cn-hangzhou'],
      options: { credentialAlias: 'old', perfDays: 30, items: ['cloud_resources', 'metrics'], jumpHosts: [], concurrency: 10 },
      ...overrides
    })
    taskApi.list.mockResolvedValue({ items: [task], total: 1, page: 1, size: 20 })
    taskApi.detail.mockResolvedValue(task)
    return task
  }

  it('再次同步不预选仍有效的旧凭据，使用原节点、全部地域及周期创建新任务', async () => {
    cloudTask()
    const key = { nodeId: 'n1', type: 'cloud_ak_sk', autoDelete: true }
    credentialApi.list.mockResolvedValue([
      { ...key, alias: 'old' }, { ...key, alias: 'second' }, { ...key, alias: 'other', nodeId: 'n2' },
      { ...key, alias: 'deleting', cleanupStatus: 'pending' }, { ...key, alias: 'busy', inUse: true }
    ])
    const { wrapper } = mountPanel()
    await flushPromises()
    await button(wrapper, '再次同步').trigger('click')
    await flushPromises()
    const dialog = wrapper.getComponent(CloudResyncDialog)
    const select = dialog.getComponent({ name: 'ElSelect' })
    expect(select.props('modelValue')).toBe('')
    expect(dialog.findAllComponents({ name: 'ElOption' }).map(o => o.props('value'))).toEqual(['old', 'second'])
    expect(button(wrapper, '开始同步').attributes('disabled')).toBeDefined()
    expect(dialog.text()).toContain('阿里云')
    expect(dialog.text()).toContain('北京')
    expect(dialog.text()).toContain('杭州')
    expect(dialog.text()).not.toContain('cn-beijing')
    expect(dialog.text()).toContain('30 天')
    select.vm.$emit('update:modelValue', 'second')
    await flushPromises()
    await button(wrapper, '开始同步').trigger('click')
    await flushPromises()
    expect(cloudSyncApi.trigger).toHaveBeenCalledWith('p1', {
      sourceTaskId: 't1', nodeId: 'n1', provider: 'aliyun', regions: ['cn-beijing', 'cn-hangzhou'],
      perfDays: 30, credentialAlias: 'second'
    })
    expect(taskApi.retry).not.toHaveBeenCalled()
    expect(wrapper.findComponent(CloudResyncDialog).exists()).toBe(false)
    await button(wrapper, '再次同步').trigger('click')
    await flushPromises()
    expect(wrapper.getComponent(CloudResyncDialog).getComponent({ name: 'ElSelect' }).props('modelValue')).toBe('')
  })

  it('详情再次同步可在原凭据已删除时录入新凭据，提交失败后允许重试', async () => {
    cloudTask()
    const { wrapper } = mountPanel()
    await flushPromises()
    await button(wrapper, '详情').trigger('click')
    await flushPromises()
    const action = wrapper.findAll('.el-drawer button').find(b => b.text() === '再次同步')
    expect(action).toBeTruthy()
    await action!.trigger('click')
    await flushPromises()
    await button(wrapper, '录入凭据').trigger('click')
    await flushPromises()
    const form = wrapper.getComponent(CredentialDialog)
    expect(form.props()).toMatchObject({ nodeId: 'n1', method: 'cloud_api', projectId: 'p1', sampling: false })
    form.vm.$emit('saved', { alias: 'fresh', nodeId: 'n1', type: 'cloud_ak_sk', autoDelete: true })
    await flushPromises()
    cloudSyncApi.trigger.mockRejectedValueOnce(new Error('offline'))
    await button(wrapper, '开始同步').trigger('click')
    await flushPromises()
    expect(cloudSyncApi.trigger).toHaveBeenCalledWith('p1', expect.objectContaining({ credentialAlias: 'fresh' }))
    expect(wrapper.findComponent(CloudResyncDialog).exists()).toBe(true)
    expect(message.success).not.toHaveBeenCalled()
  })

  it('仅成功且没有失败目标的云同步任务提供再次同步，切换项目清空弹窗', async () => {
    const { wrapper, session } = mountPanel()
    await flushPromises()
    pushed?.([makeTask({ status: 'completed' }), makeTask({ method: 'cloud_api', status: 'failed', id: 't2' })])
    await flushPromises()
    expect(wrapper.text()).not.toContain('再次同步')
    pushed?.([cloudTask()])
    await flushPromises()
    await button(wrapper, '再次同步').trigger('click')
    await flushPromises()
    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    await flushPromises()
    expect(wrapper.findComponent(CloudResyncDialog).exists()).toBe(false)
    expect(cloudSyncApi.trigger).not.toHaveBeenCalled()
  })

  it.each([['PM', false], ['ENGINEER', true]] as const)('无写入权限或已归档时不能再次同步 %s', async (role, archived) => {
    cloudTask()
    const { wrapper } = mountPanel(role, archived)
    await flushPromises()
    expect(button(wrapper, '再次同步').attributes('disabled')).toBeDefined()
  })

  it('收到推送后更新任务状态与进度', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()

    pushed?.([
      makeTask({ status: 'completed', percent: 100 }),
      makeTask({ id: 't2', name: '新增任务', status: 'pending', percent: 0 })
    ])
    await flushPromises()

    expect(wrapper.text()).toContain('已完成')
    expect(wrapper.text()).toContain('100%')
    expect(wrapper.text()).toContain('新增任务')
  })

  it('从 WinRM 未开启的失败行转到单机命令', async () => {
    const task = makeTask({ method: 'winrm', status: 'failed',
      failures: [{ target: 'win-01', reason: 'winrm_disabled', detail: '' }] })
    taskApi.list.mockResolvedValue({ items: [task], total: 1 })
    taskApi.detail.mockResolvedValue(task)
    const { wrapper } = mountPanel()
    await flushPromises()
    await button(wrapper, '详情').trigger('click')
    await flushPromises()
    await button(wrapper, '改用 Agent').trigger('click')
    await flushPromises()
    expect(screenText(wrapper)).toContain('生成命令')
    expect(screenText(wrapper)).toContain('win-01')
    expect(taskApi.retry).not.toHaveBeenCalled()
  })

  it('云任务目标和重试选项显示中文，重试保留原始目标', async () => {
    const target = 'ctyun:200000002401'
    const task = cloudTask({ status: 'failed', targets: [target],
      failures: [{ target, reason: 'credential_invalid', detail: '' }] })
    credentialApi.list.mockResolvedValue([{ nodeId: task.nodeId, type: 'cloud_ak_sk', alias: 'old' }])
    const { wrapper } = mountPanel()
    await flushPromises()
    await button(wrapper, '详情').trigger('click')
    await flushPromises()
    expect(screenText(wrapper)).toContain('天翼云 · 长沙42')
    expect(screenText(wrapper)).toContain('同步失败地域')
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    const retry = wrapper.getComponent({ name: 'RetryDialog' })
    expect(retry.text()).toContain('天翼云 · 长沙42')
    expect(retry.text()).not.toContain(target)
    await button(wrapper, '确认重试').trigger('click')
    await flushPromises()
    expect(taskApi.retry).toHaveBeenCalledWith('p1', task.id, { targets: [target], credentialAlias: 'old' })
  })

  it('重试时只提交选中的主机与新凭据', async () => {
    const task = makeTask({ status: 'failed', failures: ['a', 'b'].map(target =>
      ({ target, reason: 'credential_invalid', detail: '' })) })
    taskApi.list.mockResolvedValue({ items: [task], total: 1 })
    credentialApi.list.mockResolvedValue([{ nodeId: task.nodeId, type: 'ssh_key', alias: 'new' }])
    const { wrapper } = mountPanel()
    await flushPromises()
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    const dialog = wrapper.getComponent({ name: 'RetryDialog' })
    dialog.getComponent({ name: 'ElCheckboxGroup' }).vm.$emit('update:modelValue', ['b'])
    expect(button(wrapper, '确认重试').attributes('disabled')).toBeDefined()
    dialog.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'new')
    await flushPromises()
    expect(button(wrapper, '确认重试').attributes('disabled')).toBeUndefined()
    await button(wrapper, '确认重试').trigger('click')
    await flushPromises()
    expect(taskApi.retry).toHaveBeenCalledWith('p1', task.id, { targets: ['b'], credentialAlias: 'new' })
  })

  it('查看详情展示失败原因并重试失败主机', async () => {
    const failed = makeTask({
      status: 'failed',
      percent: 100,
      failures: [{ target: '10.0.0.2', reason: 'credential_invalid', detail: 'authentication failed' }]
    })
    taskApi.list.mockResolvedValue({ items: [failed], total: 1, page: 1, size: 20 })
    taskApi.detail.mockResolvedValue(failed)
    credentialApi.list.mockResolvedValue([{ alias: 'prod-ssh', nodeId: failed.nodeId, type: 'ssh_password' }])
    const { wrapper } = mountPanel()
    await flushPromises()

    await button(wrapper, '详情').trigger('click')
    await flushPromises()

    expect(taskApi.detail).toHaveBeenCalledWith('p1', 't1')
    expect(screenText(wrapper)).toContain('失败主机 (1)')
    expect(screenText(wrapper)).toContain('创建时间')
    expect(screenText(wrapper)).toContain('凭据错误')
    expect(screenText(wrapper)).toContain('authentication failed')

    taskApi.list.mockClear()
    await button(wrapper, '重试').trigger('click')
    await flushPromises()

    expect(taskApi.retry).not.toHaveBeenCalled()
    await button(wrapper, '确认重试').trigger('click')
    await flushPromises()
    expect(taskApi.retry).toHaveBeenCalledWith('p1', 't1', { targets: ['10.0.0.2'], credentialAlias: 'prod-ssh' })
    expect(message.success).toHaveBeenCalledWith('已创建重试任务')
    expect(taskApi.list).toHaveBeenCalledTimes(1)
  })

  it('取消进行中的任务需确认并刷新列表', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()

    await button(wrapper, '取消').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalled()
    expect(taskApi.cancel).toHaveBeenCalledWith('p1', 't1')
    expect(message.success).toHaveBeenCalledWith('任务已取消')
  })

  it('展示采样列并支持停止采样（仅 TASK 权限）', async () => {
    const sampling = {
      enabled: true,
      days: 14,
      startedAt: '2026-12-22T02:00:00Z',
      expiresAt: '2027-01-05T02:00:00Z',
      status: 'running',
      total: 2,
      pending: 0,
      running: 1,
      degraded: 0,
      stopping: 0,
      completed: 0,
      stopped: 0,
      failed: 0,
      skipped: 1
    }
    const task = makeTask({ status: 'completed', percent: 100, sampling })
    taskApi.list.mockResolvedValue({ items: [task], total: 1, page: 1, size: 20 })
    taskApi.detail.mockResolvedValue(task)
    taskApi.stopSampling.mockResolvedValue({ ...task, sampling: { ...sampling, status: 'stopping' } })
    taskApi.sampling.mockResolvedValue({ jobs: { items: [], total: 0, page: 1, size: 10 }, skips: [] })
    confirm.mockResolvedValue(undefined)
    const { wrapper } = mountPanel()
    await flushPromises()
    expect(wrapper.text()).toContain('采样中')
    await button(wrapper, '停止采样').trigger('click')
    await flushPromises()
    expect(taskApi.stopSampling).toHaveBeenCalledWith('p1', 't1')
  })

  it('删除已结束任务需确认并刷新列表', async () => {
    const failed = makeTask({
      id: 't-failed',
      name: '失败采集',
      status: 'failed',
      percent: 100,
      failures: [{ target: '10.0.0.2', reason: 'credential_invalid', detail: 'authentication failed' }]
    })
    taskApi.list.mockResolvedValue({ items: [failed], total: 1, page: 1, size: 20 })
    const { wrapper } = mountPanel()
    await flushPromises()

    await button(wrapper, '删除').trigger('click')
    await flushPromises()

    expect(confirm.mock.calls[0][0]).toContain('失败采集')
    expect(taskApi.remove).toHaveBeenCalledWith('p1', 't-failed')
    expect(message.success).toHaveBeenCalledWith('任务已删除')
    expect(taskApi.list).toHaveBeenCalledTimes(2)
  })

  it('进行中任务不显示删除按钮，取消确认不会调用删除接口', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    expect(wrapper.findAll('button').filter((item) => item.text().trim() === '删除')).toHaveLength(0)
    wrapper.unmount()

    const failed = makeTask({ id: 't-failed', name: '失败采集', status: 'failed', percent: 100 })
    taskApi.list.mockResolvedValue({ items: [failed], total: 1, page: 1, size: 20 })
    const second = mountPanel()
    await flushPromises()
    confirm.mockRejectedValueOnce('cancel')
    await button(second.wrapper, '删除').trigger('click')
    await flushPromises()
    expect(taskApi.remove).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalledWith('任务已删除')
  })

  it('性能采样进行中的任务删除按钮置灰并提示先停止采样', async () => {
    const sampling = {
      enabled: true,
      days: 14,
      startedAt: '2026-12-22T02:00:00Z',
      expiresAt: '2027-01-05T02:00:00Z',
      status: 'running',
      total: 1,
      pending: 0,
      running: 1,
      degraded: 0,
      stopping: 0,
      completed: 0,
      stopped: 0,
      failed: 0,
      skipped: 0
    }
    const task = makeTask({ status: 'completed', percent: 100, sampling })
    taskApi.list.mockResolvedValue({ items: [task], total: 1, page: 1, size: 20 })
    const { wrapper } = mountPanel()
    await flushPromises()

    const remove = button(wrapper, '删除')
    expect(remove.attributes('disabled')).toBeDefined()
    expect(remove.attributes('title')).toBe('请先停止性能采样')
  })

  it('非工程师角色删除已结束任务按钮置灰并提示无权限', async () => {
    const failed = makeTask({ id: 't-failed', name: '失败采集', status: 'failed', percent: 100 })
    taskApi.list.mockResolvedValue({ items: [failed], total: 1, page: 1, size: 20 })
    const { wrapper } = mountPanel('PM')
    await flushPromises()

    const remove = button(wrapper, '删除')
    expect(remove.attributes('disabled')).toBeDefined()
    expect(remove.attributes('title')).toBe(DENIED_TITLE)
  })

  it('非工程师角色写操作置灰并提示无权限', async () => {
    const { wrapper } = mountPanel('PM')
    await flushPromises()

    const create = button(wrapper, '新建采集任务')
    expect(create.attributes('disabled')).toBeDefined()
    expect(create.attributes('title')).toBe(DENIED_TITLE)
    const cancel = button(wrapper, '取消')
    expect(cancel.attributes('disabled')).toBeDefined()
    expect(cancel.attributes('title')).toBe(DENIED_TITLE)
  })

  it('归档项目写操作置灰', async () => {
    const { wrapper } = mountPanel('ENGINEER', true)
    await flushPromises()

    expect(button(wrapper, '新建采集任务').attributes('disabled')).toBeDefined()
    expect(button(wrapper, '取消').attributes('disabled')).toBeDefined()
  })

  it('云 API 缺失项与 sudoers 片段入口可用，补齐入口触发对应操作', async () => {
    cloudSyncApi.listSupplements.mockResolvedValue([
      {
        id: 's1',
        provider: 'tencent',
        region: 'ap-guangzhou',
        item: '对象存储桶统计',
        reason: 'COS 无直接 API',
        fallback: 'customer_import',
        updatedAt: '2026-12-21T00:00:00Z'
      }
    ])
    const { wrapper } = mountPanel()
    await flushPromises()

    expect(wrapper.text()).toContain('云 API 缺失项 (1)')
    await button(wrapper, '云 API 缺失项').trigger('click')
    await flushPromises()
    const supplementsDialog = wrapper.findComponent(CloudSupplementsDialog)
    expect(supplementsDialog.props('modelValue')).toBe(true)

    supplementsDialog.vm.$emit('host-collect', {
      id: 's2',
      provider: 'aliyun',
      region: 'cn-hangzhou',
      item: '内存使用率监控',
      reason: '未装云监控 Agent',
      fallback: 'host_collect',
      updatedAt: '2026-12-21T00:00:00Z'
    })
    await flushPromises()
    expect(wrapper.findComponent(TaskFormDialog).props('modelValue')).toBe(true)

    supplementsDialog.vm.$emit('customer-import', {})
    await flushPromises()
    expect(wrapper.emitted('open-import')).toBeTruthy()

    await button(wrapper, 'sudoers 片段').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent(SudoersDialog).props('modelValue')).toBe(true)
    expect(hostApi.sudoers).toHaveBeenCalledWith('p1')
  })

  it('切换项目时重新加载并重建订阅，卸载时取消订阅', async () => {
    const { wrapper, session } = mountPanel()
    await flushPromises()

    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    await flushPromises()

    expect(stopStream).toHaveBeenCalledTimes(1)
    expect(stream.subscribeCollectTaskStream).toHaveBeenLastCalledWith('p2', expect.any(Function), expect.any(Object))
    expect(taskApi.list).toHaveBeenLastCalledWith('p2', { page: 1, size: 20 })

    wrapper.unmount()
    expect(stopStream).toHaveBeenCalledTimes(2)
  })
})
