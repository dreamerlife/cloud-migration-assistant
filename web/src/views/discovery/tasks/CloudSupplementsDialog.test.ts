import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { CloudSupplement } from '@/api/cloudSync'

const cloudSyncApi = vi.hoisted(() => ({
  trigger: vi.fn(),
  listResources: vi.fn(),
  listSupplements: vi.fn()
}))

vi.mock('@/api/cloudSync', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/cloudSync')>()
  return { ...actual, cloudSyncApi }
})

import CloudSupplementsDialog from './CloudSupplementsDialog.vue'
import { useSession } from '@/stores/session'

const ITEMS: CloudSupplement[] = [
  {
    id: 's1',
    provider: 'tencent',
    region: 'ap-guangzhou',
    item: '对象存储桶对象数、容量、存储类型',
    reason: 'COS 无直接获取桶大小的 API',
    fallback: 'customer_import',
    updatedAt: '2026-12-21T00:00:00Z'
  },
  {
    id: 's2',
    provider: 'aliyun',
    region: 'cn-hangzhou',
    item: '内存/磁盘使用率监控',
    reason: '依赖云监控 Agent 上报',
    fallback: 'host_collect',
    updatedAt: '2026-12-21T00:00:00Z'
  },
  {
    id: 's3',
    provider: 'huawei',
    region: 'cn-north-4',
    item: 'OBS 桶对象数/容量',
    reason: '后台统计存在时延',
    fallback: 'none',
    updatedAt: '2026-12-21T00:00:00Z'
  }
]

function mountDialog(role: Role = 'ENGINEER') {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ id: 'p1', roles: [role] })])
  return mount(CloudSupplementsDialog, {
    props: { modelValue: true, projectId: 'p1' },
    global: { directives: { loading: ElLoadingDirective, perm: vPerm } }
  })
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

describe('云 API 缺失项弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    cloudSyncApi.listSupplements.mockResolvedValue(ITEMS)
  })

  it('展示缺失项与补齐来源并提供补齐入口', async () => {
    const wrapper = mountDialog()
    await flushPromises()

    expect(cloudSyncApi.listSupplements).toHaveBeenCalledWith('p1', undefined)
    const text = wrapper.text()
    expect(text).toContain('腾讯云')
    expect(text).toContain('广州')
    expect(text).toContain('杭州')
    expect(text).toContain('北京四')
    expect(text).not.toContain('ap-guangzhou')
    expect(text).toContain('对象存储桶对象数、容量、存储类型')
    expect(text).toContain('客户导入')
    expect(text).toContain('主机内采集')
    expect(text).toContain('无')

    await button(wrapper, '主机内采集').trigger('click')
    expect(wrapper.emitted('host-collect')?.[0]?.[0]).toEqual(ITEMS[1])

    await button(wrapper, '导入补齐').trigger('click')
    expect(wrapper.emitted('customer-import')?.[0]?.[0]).toEqual(ITEMS[0])
  })

  it('按云厂商筛选缺失项', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    cloudSyncApi.listSupplements.mockClear()

    const select = wrapper.findComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 'tencent')
    await flushPromises()

    expect(cloudSyncApi.listSupplements).toHaveBeenCalledWith('p1', 'tencent')
  })

  it('非工程师角色补齐入口置灰并提示无权限', async () => {
    const wrapper = mountDialog('PM')
    await flushPromises()

    const hostButton = button(wrapper, '主机内采集')
    expect(hostButton.attributes('disabled')).toBeDefined()
    expect(hostButton.attributes('title')).toBe(DENIED_TITLE)
    const importButton = button(wrapper, '导入补齐')
    expect(importButton.attributes('disabled')).toBeDefined()
    expect(importButton.attributes('title')).toBe(DENIED_TITLE)
  })
})
