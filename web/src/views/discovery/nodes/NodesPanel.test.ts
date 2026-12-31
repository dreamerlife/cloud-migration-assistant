import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { NodeInfo } from '@/api/nodes'

const nodeApi = vi.hoisted(() => ({
  list: vi.fn(),
  registrationInfo: vi.fn(),
  createToken: vi.fn(),
  revoke: vi.fn()
}))
const stream = vi.hoisted(() => ({ subscribeNodeStream: vi.fn() }))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())

vi.mock('@/api/nodes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/nodes')>()
  return { ...actual, nodeApi }
})
vi.mock('@/api/stream', () => stream)
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))
vi.mock('element-plus/es/components/message-box/index', () => ({ ElMessageBox: { confirm } }))

import NodesPanel from './NodesPanel.vue'
import { useSession } from '@/stores/session'

function makeNode(overrides: Partial<NodeInfo> = {}): NodeInfo {
  return {
    id: 'n1',
    projectId: 'p1',
    mode: 'collect',
    name: '采集节点-1',
    version: '1.0.0',
    online: true,
    lastSeen: '2026-12-16T00:00:00Z',
    registeredAt: '2026-12-15T00:00:00Z',
    certExpiresAt: '2027-12-16T00:00:00Z',
    lastSeq: 12,
    revoked: false,
    ...overrides
  }
}

let pushed: ((nodes: NodeInfo[]) => void) | null = null
let stopStream: ReturnType<typeof vi.fn>

function mountPanel(role: Role = 'ENGINEER') {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ id: 'p1', roles: [role] })])
  const wrapper = mount(NodesPanel, {
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

function dialogInput(wrapper: VueWrapper, placeholder: string) {
  const found = wrapper
    .findAll<HTMLInputElement>('.el-dialog input')
    .find((item) => (item.attributes('placeholder') ?? '').includes(placeholder))
  if (!found) throw new Error(`未找到输入框：${placeholder}`)
  return found
}

async function openRegister(wrapper: VueWrapper) {
  await button(wrapper, '生成注册命令').trigger('click')
  await flushPromises()
}

describe('采集节点面板', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    pushed = null
    stopStream = vi.fn()
    stream.subscribeNodeStream.mockImplementation((_projectId: string, onNodes: (nodes: NodeInfo[]) => void) => {
      pushed = onNodes
      return stopStream
    })
    nodeApi.list.mockResolvedValue([makeNode()])
    nodeApi.registrationInfo.mockResolvedValue({ grpcAddress: 'console.example.com:9090' })
    nodeApi.createToken.mockResolvedValue({
      token: 'plain-token',
      mode: 'collect',
      expiresAt: '2026-12-17T00:00:00Z'
    })
    nodeApi.revoke.mockResolvedValue(undefined)
    confirm.mockResolvedValue({})
  })

  it('加载节点列表并订阅实时推送', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()

    expect(nodeApi.list).toHaveBeenCalledWith('p1')
    expect(stream.subscribeNodeStream).toHaveBeenCalledWith('p1', expect.any(Function), expect.any(Object))
    expect(wrapper.text()).toContain('采集节点-1')
    expect(wrapper.text()).toContain('在线')
  })

  it('收到推送后整体替换列表', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()

    pushed?.([makeNode({ id: 'n2', name: '迁移节点-2', mode: 'migrate', online: false })])
    await flushPromises()

    expect(wrapper.text()).toContain('迁移节点-2')
    expect(wrapper.text()).toContain('离线')
    expect(wrapper.text()).not.toContain('采集节点-1')
  })

  it('生成可直接执行的注册命令', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)

    expect(nodeApi.registrationInfo).toHaveBeenCalledWith('p1')
    const name = dialogInput(wrapper, 'web-01')
    name.element.value = 'web-01'
    await name.trigger('input')
    await flushPromises()

    const create = wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))
    await create?.trigger('click')
    await flushPromises()

    expect(nodeApi.createToken).toHaveBeenCalledWith('p1', 'collect')
    const command = wrapper.find<HTMLTextAreaElement>('.el-dialog textarea').element.value
    expect(command).toContain('/api/v1/public/nodes/install.sh')
    expect(command).toContain('curl -fsSL ')
    expect(command).toContain("--token 'plain-token'")
    expect(command).toContain("--grpc-addr 'console.example.com:9090'")
    expect(command).toContain("--name 'web-01'")
    expect(command).toContain("--mode 'collect'")
    expect(command).toContain("--console '")
    expect(command).not.toContain('--agent-advertise-addr')
    expect(command).not.toContain('--insecure')
  })

  it('填写 Agent 接入地址后写入注册命令参数', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)

    const name = dialogInput(wrapper, 'web-01')
    name.element.value = 'web-01'
    await name.trigger('input')
    const advertise = dialogInput(wrapper, '10.0.0.9:8443')
    advertise.element.value = '10.0.0.9:8443'
    await advertise.trigger('input')
    await flushPromises()

    const create = wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))
    await create?.trigger('click')
    await flushPromises()

    expect(nodeApi.createToken).toHaveBeenCalledWith('p1', 'collect')
    const command = wrapper.find<HTMLTextAreaElement>('.el-dialog textarea').element.value
    expect(command).toContain("--agent-advertise-addr '10.0.0.9:8443' \\")
    expect(command).toContain('--config /etc/cma/node.yaml')
  })

  it('Agent 接入地址格式非法时不生成注册令牌', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)

    const name = dialogInput(wrapper, 'web-01')
    name.element.value = 'web-01'
    await name.trigger('input')
    const advertise = dialogInput(wrapper, '10.0.0.9:8443')
    advertise.element.value = '10.0.0.9:99999'
    await advertise.trigger('input')
    await flushPromises()

    const create = wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))
    await create?.trigger('click')
    await flushPromises()

    expect(nodeApi.createToken).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('格式不正确，如 10.0.0.9:8443'))
  })

  it('控制台使用自签证书时在命令中加入跳过校验参数', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)

    const name = dialogInput(wrapper, 'web-01')
    name.element.value = 'web-01'
    await name.trigger('input')
    await wrapper.find('.el-dialog input[type="checkbox"]').setValue(true)
    await flushPromises()

    const create = wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))
    await create?.trigger('click')
    await flushPromises()

    const command = wrapper.find<HTMLTextAreaElement>('.el-dialog textarea').element.value
    expect(command).toContain('curl -fsSL -k ')
    expect(command).toContain('--insecure')
    expect(command).not.toContain('--agent-install-insecure')
  })

  it('Linux Agent 下载证书校验独立于节点注册', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)
    await dialogInput(wrapper, 'web-01').setValue('web-01')
    await wrapper.findAll('.el-dialog input[type="checkbox"]')[1].setValue(true)
    await wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))?.trigger('click')
    await flushPromises()
    const command = wrapper.find<HTMLTextAreaElement>('.el-dialog textarea').element.value
    expect(command).toContain('--agent-install-insecure')
    expect(command).not.toContain('--insecure')
    expect(command).not.toContain('curl -fsSL -k')
  })

  it('迁移节点不携带采集模式的 Agent 参数', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)
    await dialogInput(wrapper, 'web-01').setValue('web-01')
    await dialogInput(wrapper, '10.0.0.9:8443').setValue('invalid')
    await wrapper.findAll('.el-dialog input[type="checkbox"]')[1].setValue(true)
    await wrapper.findAll('.el-dialog input[type="radio"]')[1].setValue(true)
    await flushPromises()
    expect(wrapper.text()).not.toContain('Agent 接入地址')
    await wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))?.trigger('click')
    await flushPromises()
    const command = wrapper.find<HTMLTextAreaElement>('.el-dialog textarea').element.value
    expect(command).toContain("--mode 'migrate'")
    expect(command).not.toContain('--agent-')
  })

  it('缺少节点名称或接入地址时不调用接口', async () => {
    nodeApi.registrationInfo.mockResolvedValue({ grpcAddress: null })
    const { wrapper } = mountPanel()
    await flushPromises()
    await openRegister(wrapper)

    const create = wrapper.findAll('.el-dialog button').find((item) => item.text().includes('生成'))
    await create?.trigger('click')
    await flushPromises()

    expect(nodeApi.createToken).not.toHaveBeenCalled()
    // el-form-item 的错误状态有 100 毫秒防抖，需等待渲染
    await vi.waitFor(() => expect(wrapper.text()).toContain('请填写节点名称'))
    expect(wrapper.text()).toContain('请填写节点接入地址')
  })

  it('注销节点需确认，成功后刷新列表', async () => {
    const { wrapper } = mountPanel()
    await flushPromises()
    nodeApi.list.mockClear()

    await button(wrapper, '注销').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalled()
    expect(nodeApi.revoke).toHaveBeenCalledWith('p1', 'n1')
    expect(nodeApi.list).toHaveBeenCalledTimes(1)
  })

  it('取消确认时不注销', async () => {
    confirm.mockRejectedValue(new Error('cancel'))
    const { wrapper } = mountPanel()
    await flushPromises()

    await button(wrapper, '注销').trigger('click')
    await flushPromises()

    expect(nodeApi.revoke).not.toHaveBeenCalled()
  })

  it('非工程师角色不能生成命令与注销', async () => {
    const { wrapper } = mountPanel('PM')
    await flushPromises()

    expect(button(wrapper, '生成注册命令').attributes('disabled')).toBeDefined()
    expect(button(wrapper, '注销').attributes('disabled')).toBeDefined()
  })

  it('切换项目时重新加载并重建订阅，卸载时取消订阅', async () => {
    const { wrapper, session } = mountPanel()
    await flushPromises()

    session.setProjects([makeProject({ id: 'p2', roles: ['ENGINEER'] })])
    await flushPromises()

    expect(stopStream).toHaveBeenCalledTimes(1)
    expect(stream.subscribeNodeStream).toHaveBeenLastCalledWith('p2', expect.any(Function), expect.any(Object))

    wrapper.unmount()
    expect(stopStream).toHaveBeenCalledTimes(2)
  })
})
