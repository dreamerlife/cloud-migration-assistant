import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus'

const credentialApi = vi.hoisted(() => ({ list: vi.fn(), save: vi.fn(), remove: vi.fn() }))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())

vi.mock('@/api/credentials', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/credentials')>()
  return { ...actual, credentialApi }
})
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))
vi.mock('element-plus/es/components/message-box/index', () => ({ ElMessageBox: { confirm } }))

import { vPerm } from '@/directives/perm'
import { useSession } from '@/stores/session'
import CredentialsDrawer from './CredentialsDrawer.vue'

function mountDrawer() {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([
    {
      id: 'p1',
      name: '项目',
      customer: '客户',
      clouds: [],
      startDate: '',
      endDate: '',
      status: 'active',
      retentionDays: 30,
      archivedAt: null,
      createdAt: '',
      updatedAt: '',
      roles: ['ENGINEER']
    }
  ])
  const wrapper = mount(CredentialsDrawer, {
    props: {
      modelValue: true,
      projectId: 'p1',
      nodes: [{ id: 'n1', name: '采集节点-1', mode: 'collect', online: true } as never]
    },
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

describe('凭据管理抽屉', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    credentialApi.list.mockResolvedValue([
      {
        alias: 'used-cred',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: false,
        inUse: true,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      },
      {
        alias: 'free-cred',
        type: 'ssh_password',
        nodeId: 'n1',
        autoDelete: true,
        inUse: false,
        createdAt: '2026-12-17T00:00:00Z',
        updatedAt: '2026-12-17T00:00:00Z'
      }
    ])
    credentialApi.remove.mockResolvedValue(undefined)
    confirm.mockResolvedValue(undefined)
  })

  it('使用所选在线节点和凭据类型新增，保存后重新加载', async () => {
    const { wrapper } = mountDrawer()
    await flushPromises()
    wrapper.findAllComponents({ name: 'ElSelect' })[1].vm.$emit('update:modelValue', 'winrm')
    await wrapper.findAll('button').find(b => b.text() === '新增凭据')!.trigger('click')
    const dialog = wrapper.getComponent({ name: 'CredentialDialog' })
    expect(dialog.props()).toMatchObject({ nodeId: 'n1', method: 'winrm', modelValue: true })
    dialog.vm.$emit('saved')
    await flushPromises()
    expect(credentialApi.list).toHaveBeenCalledTimes(2)
  })

  it('展示使用状态，使用中禁删，空闲可确认删除', async () => {
    const { wrapper } = mountDrawer()
    await flushPromises()
    expect(wrapper.text()).toContain('used-cred')
    expect(wrapper.text()).toContain('使用中')
    expect(wrapper.text()).toContain('空闲')
    const usedRow = wrapper.findAll('tr').find((row) => row.text().includes('used-cred'))
    const freeRow = wrapper.findAll('tr').find((row) => row.text().includes('free-cred'))
    if (!usedRow || !freeRow) throw new Error('未找到凭据行')
    const usedButton = usedRow.find('button')
    const freeButton = freeRow.find('button')
    const disabled = usedButton.attributes('disabled') !== undefined
      || usedButton.classes().includes('is-disabled')
    expect(disabled).toBe(true)
    await freeButton.trigger('click')
    await flushPromises()
    expect(credentialApi.remove).toHaveBeenCalledWith('p1', 'free-cred')
  })
})
