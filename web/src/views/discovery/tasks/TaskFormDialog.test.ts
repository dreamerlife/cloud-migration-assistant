import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import type { NodeInfo } from '@/api/nodes'
import type { CollectTask } from '@/api/collectTasks'

const taskApi = vi.hoisted(() => ({
  list: vi.fn(),
  detail: vi.fn(),
  create: vi.fn(),
  retry: vi.fn(),
  cancel: vi.fn()
}))
const credentialApi = vi.hoisted(() => ({ list: vi.fn(), save: vi.fn() }))
const agentApi = vi.hoisted(() => ({ installInfo: vi.fn(), createInstallToken: vi.fn(), deploy: vi.fn() }))
const cloudSyncApi = vi.hoisted(() => ({
  trigger: vi.fn(),
  listResources: vi.fn(),
  listSupplements: vi.fn()
}))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/api/collectTasks', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/collectTasks')>()
  return { ...actual, taskApi }
})
vi.mock('@/api/credentials', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/credentials')>()
  return { ...actual, credentialApi }
})
vi.mock('@/api/agents', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/agents')>()
  return { ...actual, agentApi }
})
vi.mock('@/api/cloudSync', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/cloudSync')>()
  return { ...actual, cloudSyncApi }
})
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

import TaskFormDialog from './TaskFormDialog.vue'
import CredentialDialog from './CredentialDialog.vue'

const NODES: NodeInfo[] = [
  {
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
    agentAdvertiseAddr: '10.0.0.9:8443'
  },
  {
    id: 'n2',
    projectId: 'p1',
    mode: 'collect',
    name: '离线节点',
    version: '1.0.0',
    online: false,
    lastSeen: null,
    registeredAt: '2026-12-16T00:00:00Z',
    certExpiresAt: '2027-12-16T00:00:00Z',
    lastSeq: 0,
    revoked: false
  },
  {
    id: 'n3',
    projectId: 'p1',
    mode: 'migrate',
    name: '迁移节点',
    version: '1.0.0',
    online: true,
    lastSeen: '2026-12-17T00:00:00Z',
    registeredAt: '2026-12-16T00:00:00Z',
    certExpiresAt: '2027-12-16T00:00:00Z',
    lastSeq: 1,
    revoked: false
  }
]

const CREATED: CollectTask = {
  id: 't-new',
  projectId: 'p1',
  nodeId: 'n1',
  name: '生产采集',
  method: 'ssh',
  targets: ['10.0.0.1'],
  options: { credentialAlias: 'ssh-a', jumpHosts: [], items: [], perfDays: 7, concurrency: 50 },
  status: 'pending',
  percent: 0,
  failures: [],
  createdBy: 'u1',
  retryOf: null,
  createdAt: '2026-12-17T00:00:00Z',
  updatedAt: '2026-12-17T00:00:00Z',
  startedAt: null,
  finishedAt: null
}

function mountDialog() {
  const wrapper = mount(TaskFormDialog, {
    props: { modelValue: true, projectId: 'p1', nodes: NODES }
  })
  return wrapper
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

async function selectByIndex(wrapper: VueWrapper, index: number, value: string | string[]) {
  const selects = wrapper.findAllComponents({ name: 'ElSelect' })
  if (!selects[index]) throw new Error(`未找到第 ${index + 1} 个下拉框`)
  selects[index].vm.$emit('update:modelValue', value)
  await flushPromises()
}

async function fillRequired(wrapper: VueWrapper) {
  await wrapper.find('input[placeholder="生产采集"]').setValue('生产采集')
  await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue('10.0.0.1')
  await selectByIndex(wrapper, 0, 'n1')
  await selectByIndex(wrapper, 1, 'ssh-a')
}

describe('新建采集任务弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    credentialApi.list.mockResolvedValue([
      {
        alias: 'ssh-a',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      },
      {
        alias: 'win-a',
        type: 'winrm_password',
        nodeId: 'n1',
        autoDelete: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      }
    ])
    taskApi.create.mockResolvedValue(CREATED)
    agentApi.installInfo.mockResolvedValue({
      serverAddr: '10.0.0.10:8443',
      consoleUrl: '',
      insecure: false
    })
  })

  it('校验必填项与目标数量上限', async () => {
    const wrapper = mountDialog()
    await flushPromises()

    await button(wrapper, '创建').trigger('click')
    await flushPromises()

    expect(taskApi.create).not.toHaveBeenCalled()
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('请填写任务名称')
      expect(wrapper.text()).toContain('请选择采集节点')
      expect(wrapper.text()).toContain('请填写目标')
      expect(wrapper.text()).toContain('请选择凭据')
    })

    const tooMany = Array.from({ length: 501 }, (_, index) => `10.0.0.${index}`).join(' ')
    await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue(tooMany)
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('最多 500 个目标'))
    expect(taskApi.create).not.toHaveBeenCalled()
  })

  it('提交 SSH 任务参数并通知创建成功', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await fillRequired(wrapper)

    await button(wrapper, '创建').trigger('click')
    await flushPromises()

    expect(taskApi.create).toHaveBeenCalledWith('p1', {
      name: '生产采集',
      nodeId: 'n1',
      method: 'ssh',
      targets: ['10.0.0.1'],
      credentialAlias: 'ssh-a',
      jumpHosts: [],
      items: ['system', 'resources', 'network', 'software', 'storage', 'certificates'],
      samplingEnabled: false,
      concurrency: 50
    })
    expect(message.success).toHaveBeenCalledWith('任务已创建')
    expect(wrapper.emitted('created')?.[0]?.[0]).toEqual(CREATED)
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([false])
  })

  it('跳板机仅 SSH 可配置并校验地址与凭据', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await fillRequired(wrapper)

    await button(wrapper, '添加跳板机').trigger('click')
    await flushPromises()
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('请填写跳板机地址与凭据'))
    expect(taskApi.create).not.toHaveBeenCalled()

    const methodGroup = wrapper.findAllComponents({ name: 'ElRadioGroup' })[0]
    methodGroup.vm.$emit('update:modelValue', 'winrm')
    await flushPromises()
    expect(wrapper.find('input[placeholder="host:port"]').exists()).toBe(false)
  })

  it('持续采样模式提交 samplingEnabled 与性能周期，并拒绝自动删除凭据', async () => {
    credentialApi.list.mockResolvedValue([
      {
        alias: 'auto-del',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: true,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      },
      {
        alias: 'keep-cred',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      }
    ])
    const wrapper = mountDialog()
    await flushPromises()
    const groups = wrapper.findAllComponents({ name: 'ElRadioGroup' })
    groups[1].vm.$emit('update:modelValue', true)
    await flushPromises()
    await wrapper.find('input[placeholder="生产采集"]').setValue('持续采集')
    await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue('10.0.0.1')
    await selectByIndex(wrapper, 0, 'n1')
    await selectByIndex(wrapper, 1, 'auto-del')
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('持续采样需使用保留凭据'))
    expect(taskApi.create).not.toHaveBeenCalled()

    await selectByIndex(wrapper, 1, 'keep-cred')
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    expect(taskApi.create).toHaveBeenCalledWith(
      'p1',
      expect.objectContaining({ samplingEnabled: true, perfDays: 14, credentialAlias: 'keep-cred' })
    )
  })

  it('切换采集模式清空已选凭据', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await fillRequired(wrapper)
    const groups = wrapper.findAllComponents({ name: 'ElRadioGroup' })
    groups[1].vm.$emit('update:modelValue', true)
    await flushPromises()
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('请选择凭据'))
    expect(taskApi.create).not.toHaveBeenCalled()
  })

  it('录入凭据后自动选中新凭据', async () => {
    credentialApi.list
      .mockResolvedValueOnce([
        {
          alias: 'ssh-a',
          type: 'ssh_password',
          nodeId: 'n1',
          autoDelete: false,
          createdAt: '2026-12-17T00:00:00Z',
          updatedAt: '2026-12-17T00:00:00Z'
        }
      ])
      .mockResolvedValueOnce([
        {
          alias: 'new-cred',
          type: 'ssh_password',
          nodeId: 'n1',
          autoDelete: false,
          createdAt: '2026-12-17T00:00:00Z',
          updatedAt: '2026-12-17T00:00:00Z'
        }
      ])
    const wrapper = mountDialog()
    await flushPromises()
    await selectByIndex(wrapper, 0, 'n1')
    await button(wrapper, '录入凭据').trigger('click')
    await flushPromises()

    const credentialDialog = wrapper.findComponent(CredentialDialog)
    expect(credentialDialog.props('modelValue')).toBe(true)
    credentialDialog.vm.$emit('saved', {
      alias: 'new-cred',
      type: 'ssh_password',
      nodeId: 'n1',
      autoDelete: false,
      createdAt: '2026-12-17T00:00:00Z',
      updatedAt: '2026-12-17T00:00:00Z'
    })
    await flushPromises()

    await wrapper.find('input[placeholder="生产采集"]').setValue('生产采集')
    await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue('10.0.0.1')
    await button(wrapper, '创建').trigger('click')
    await flushPromises()
    expect(taskApi.create).toHaveBeenCalledWith('p1', expect.objectContaining({ credentialAlias: 'new-cred' }))
  })

  it('Agent 一键安装命令生成后展示 7 天命令并可复制', async () => {
    agentApi.createInstallToken.mockResolvedValue({
      id: 'tok-1',
      token: 'plain-token',
      expiresAt: '2026-12-28T00:00:00Z',
      maxUses: 100,
      serverAddr: '127.0.0.1:8443',
      installCommand: 'curl -fsSL http://console/api/v1/public/agents/install.sh | sudo bash -s -- --token plain-token',
      installCommandWindows: "& { Invoke-WebRequest 'https://console/api/v1/public/agents/install.ps1'; run -Token 'plain-token' }"
    })
    const wrapper = mountDialog()
    await flushPromises()

    const methodGroup = wrapper.findAllComponents({ name: 'ElRadioGroup' })[0]
    methodGroup.vm.$emit('update:modelValue', 'agent')
    await flushPromises()

    await button(wrapper, '生成命令').trigger('click')
    await flushPromises()

    expect(agentApi.createInstallToken).toHaveBeenCalledWith('p1', {
      maxUses: 100,
      serverAddr: '10.0.0.10:8443',
      consoleUrl: window.location.origin,
      insecure: false
    })
    expect(message.success).toHaveBeenCalledWith('安装命令已生成')
    const commandAreas = wrapper.findAll<HTMLTextAreaElement>('textarea[readonly]')
    expect(commandAreas).toHaveLength(2)
    expect(commandAreas[0].element.value).toContain('--token plain-token')
    expect(commandAreas[1].element.value).toContain('/api/v1/public/agents/install.ps1')
    expect(commandAreas[1].element.value).toContain("-Token 'plain-token'")
    expect(wrapper.findAll('.el-form-item__label').map((label) => label.text())).toEqual(
      expect.arrayContaining(['Linux', 'Windows'])
    )
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    try {
      await button(wrapper, '复制 Linux').trigger('click')
      await button(wrapper, '复制 Windows').trigger('click')
      await flushPromises()
      expect(writeText.mock.calls).toEqual(commandAreas.map((area) => [area.element.value]))
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('切换采集节点预填其 Agent 接入地址，无值时回退默认并允许手动覆盖', async () => {
    agentApi.createInstallToken.mockResolvedValue({})
    const wrapper = mountDialog()
    await flushPromises()
    const methodGroup = wrapper.findAllComponents({ name: 'ElRadioGroup' })[0]
    methodGroup.vm.$emit('update:modelValue', 'agent')
    await flushPromises()

    const address = wrapper.get<HTMLInputElement>('input[placeholder="caiji-01:8443"]')
    expect(address.element.value).toBe('10.0.0.10:8443')

    await selectByIndex(wrapper, 0, 'n1')
    expect(address.element.value).toBe('10.0.0.9:8443')

    await selectByIndex(wrapper, 0, 'n2')
    expect(address.element.value).toBe('10.0.0.10:8443')

    await address.setValue('override.example.com:8443')
    await button(wrapper, '生成命令').trigger('click')
    await flushPromises()
    expect(agentApi.createInstallToken).toHaveBeenCalledWith('p1',
      expect.objectContaining({ nodeId: 'n2', serverAddr: 'override.example.com:8443' }))
  })

  it('Windows 安装命令不可用时禁用复制并保留 Linux 命令', async () => {
    agentApi.createInstallToken.mockResolvedValue({ installCommand: 'linux', installCommandWindows: '' })
    const wrapper = mountDialog()
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'agent')
    await flushPromises()
    await button(wrapper, '生成命令').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('textarea[readonly]')).toHaveLength(1)
    expect(button(wrapper, '复制 Windows').attributes('disabled')).toBeDefined()
    expect(button(wrapper, '复制 Linux').attributes('disabled')).toBeUndefined()
  })

  it('Agent 批量下发展示不支持系统跳过与能力回退统计', async () => {
    agentApi.deploy.mockResolvedValue({
      deployTaskId: 't-agent',
      agentlessTaskId: 't-fallback',
      tokenId: 'tok-2',
      tokenExpiresAt: '2026-12-28T00:00:00Z',
      supportedTargets: ['10.0.0.1'],
      unsupportedSkipped: [
        { target: '10.0.0.2', osName: 'centos', osVersion: '6.9', reason: 'PRD 3.2.2 不支持 centos 6.9' }
      ],
      unsupportedSkippedCount: 1,
      agentlessFallbackCount: 1,
      ebpfFallbackCount: 1
    })
    const wrapper = mountDialog()
    await flushPromises()

    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'agent')
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElRadioGroup' })[1].vm.$emit('update:modelValue', 'deploy')
    await flushPromises()

    await selectByIndex(wrapper, 0, 'n1')
    await selectByIndex(wrapper, 1, 'ssh-a')
    await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue('10.0.0.1 10.0.0.2')
    await button(wrapper, '开始下发').trigger('click')
    await flushPromises()

    expect(agentApi.deploy).toHaveBeenCalledWith('p1', {
      nodeId: 'n1',
      method: 'ssh',
      targets: ['10.0.0.1', '10.0.0.2'],
      credentialAlias: 'ssh-a',
      jumpHosts: [],
      concurrency: 50,
      fallbackToAgentless: true
    })
    expect(wrapper.emitted('created')).toBeTruthy()
    expect(wrapper.text()).toContain('支持目标')
    expect(wrapper.text()).toContain('不支持跳过')
    expect(wrapper.text()).toContain('无代理回退')
    expect(wrapper.text()).toContain('能力回退')
    expect(wrapper.text()).toContain('centos 6.9')
    expect(wrapper.text()).toContain('PRD 3.2.2 不支持 centos 6.9')
    expect(wrapper.emitted('update:modelValue')).toBeFalsy()
    await button(wrapper, '查看安装任务').trigger('click')
    await button(wrapper, '查看回退任务').trigger('click')
    expect(wrapper.emitted('open-task')).toEqual([['t-agent'], ['t-fallback']])
  })

  it('从 WinRM 失败目标生成单次命令，允许覆盖控制台默认地址', async () => {
    agentApi.installInfo.mockResolvedValue({ serverAddr: 'node:8443', consoleUrl: 'https://console' })
    agentApi.createInstallToken.mockResolvedValue({})
    const wrapper = mount(TaskFormDialog, {
      props: { modelValue: true, projectId: 'p1', nodes: NODES, agentTarget: { nodeId: 'n1', target: 'web-01' } }
    })
    await flushPromises()
    expect(wrapper.text()).toContain('web-01')
    const url = wrapper.get<HTMLInputElement>('input[placeholder="https://console.example.com"]')
    expect(url.element.value).toBe('https://console')
    await url.setValue('https://inside')
    await button(wrapper, '生成命令').trigger('click')
    expect(agentApi.createInstallToken).toHaveBeenCalledWith('p1',
      expect.objectContaining({ maxUses: 1, nodeId: 'n1', consoleUrl: 'https://inside' }))
  })

  it('Agent 批量下发拒绝自动删除型凭据', async () => {
    credentialApi.list.mockResolvedValue([
      {
        alias: 'ssh-auto',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: true,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      },
      {
        alias: 'ssh-keep',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      }
    ])
    agentApi.deploy.mockResolvedValue({
      deployTaskId: 't-agent',
      agentlessTaskId: null,
      tokenId: 'tok-2',
      tokenExpiresAt: '2026-12-28T00:00:00Z',
      supportedTargets: ['10.0.0.1'],
      unsupportedSkipped: [],
      unsupportedSkippedCount: 0,
      agentlessFallbackCount: 0,
      ebpfFallbackCount: 0
    })
    const wrapper = mountDialog()
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'agent')
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElRadioGroup' })[1].vm.$emit('update:modelValue', 'deploy')
    await flushPromises()

    await selectByIndex(wrapper, 0, 'n1')
    await selectByIndex(wrapper, 1, 'ssh-auto')
    await wrapper.find('textarea[placeholder="10.0.0.1, 10.0.0.0/24, web-01"]').setValue('10.0.0.1')
    await button(wrapper, '开始下发').trigger('click')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.text()).toContain('Agent 批量下发需使用保留凭据'))
    expect(agentApi.deploy).not.toHaveBeenCalled()

    await selectByIndex(wrapper, 1, 'ssh-keep')
    await button(wrapper, '开始下发').trigger('click')
    await flushPromises()
    expect(agentApi.deploy).toHaveBeenCalledWith(
      'p1',
      expect.objectContaining({ credentialAlias: 'ssh-keep' })
    )
  })

  it('天翼云只能选择长沙42，按编号搜索仍显示中文', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'cloud_api')
    await flushPromises()
    await selectByIndex(wrapper, 0, 'ctyun')
    const regions = wrapper.findAllComponents({ name: 'ElSelect' })[1]
    const filter = regions.props('filterMethod') as (query: string) => void
    filter('2401')
    await flushPromises()
    expect(regions.props('allowCreate')).toBe(false)
    const options = regions.findAllComponents({ name: 'ElOption' })
    expect(options.map(option => option.props('label'))).toEqual(['长沙42'])
    expect(options[0].props('value')).toBe('200000002401')
  })

  it('云 API 同步选择云厂商、地域与只读 AK 凭据', async () => {
    credentialApi.list.mockResolvedValue([
      {
        alias: 'ro-ak',
        type: 'cloud_ak_sk',
        nodeId: 'n1',
        autoDelete: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      }
    ])
    cloudSyncApi.trigger.mockResolvedValue(CREATED)
    const wrapper = mountDialog()
    await flushPromises()

    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'cloud_api')
    await flushPromises()

    await selectByIndex(wrapper, 0, 'tencent')
    await selectByIndex(wrapper, 1, ['ap-guangzhou'])
    await selectByIndex(wrapper, 2, 'n1')
    await selectByIndex(wrapper, 3, 'ro-ak')
    await button(wrapper, '开始同步').trigger('click')
    await flushPromises()

    expect(cloudSyncApi.trigger).toHaveBeenCalledWith('p1', {
      nodeId: 'n1',
      provider: 'tencent',
      regions: ['ap-guangzhou'],
      credentialAlias: 'ro-ak',
      perfDays: 14
    })
    expect(wrapper.emitted('cloud-synced')).toBeTruthy()
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([false])
  })

  it('云 API 录入只读 AK 时凭据弹窗切换为 AccessKey 模式', async () => {
    credentialApi.list.mockResolvedValue([])
    const wrapper = mountDialog()
    await flushPromises()

    wrapper.findAllComponents({ name: 'ElRadioGroup' })[0].vm.$emit('update:modelValue', 'cloud_api')
    await flushPromises()
    await selectByIndex(wrapper, 2, 'n1')
    await button(wrapper, '录入凭据').trigger('click')
    await flushPromises()

    const credentialDialog = wrapper.findComponent(CredentialDialog)
    expect(credentialDialog.props('modelValue')).toBe(true)
    expect(credentialDialog.props('method')).toBe('cloud_api')
  })
})
