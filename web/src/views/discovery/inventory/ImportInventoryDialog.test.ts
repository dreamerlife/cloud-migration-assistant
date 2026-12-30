import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'
import type { InventoryImportSummary } from '@/api/inventoryImports'

const inventoryImportApi = vi.hoisted(() => ({
  downloadTemplate: vi.fn(),
  upload: vi.fn(),
  apply: vi.fn()
}))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const saveBlob = vi.hoisted(() => vi.fn())

vi.mock('@/api/inventoryImports', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/inventoryImports')>()
  return { ...actual, inventoryImportApi }
})
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))
vi.mock('@/utils/download', () => ({ saveBlob }))

import ImportInventoryDialog from './ImportInventoryDialog.vue'
import { useSession } from '@/stores/session'

function makeSummary(overrides: Partial<InventoryImportSummary> = {}): InventoryImportSummary {
  return {
    id: 'imp-1',
    projectId: 'p1',
    filename: 'inventory.csv',
    status: 'pending',
    totalRows: 10,
    matchedCount: 4,
    uncollectedCount: 2,
    extraCount: 2,
    conflictCount: 4,
    bucketRowCount: 1,
    matched: [
      {
        key: 'row-2',
        category: 'matched',
        hostId: 'h1',
        ip: '10.0.0.1',
        hostname: 'app-01',
        row: { rowNumber: 2, ip: '10.0.0.1', hostname: 'app-01', appName: '核心系统', owner: '张三', env: '生产' }
      }
    ],
    uncollected: [
      {
        key: 'row-3',
        category: 'uncollected',
        ip: '10.0.0.3',
        hostname: 'new-01',
        row: { rowNumber: 3, ip: '10.0.0.3', hostname: 'new-01', appName: '人力系统', env: '测试' }
      }
    ],
    extra: [{ key: 'host-h9', category: 'extra', hostId: 'h9', ip: '10.0.0.9', hostname: 'old-01' }],
    conflicts: [
      {
        key: 'row-6',
        category: 'conflict',
        hostId: 'h6',
        ip: '10.0.0.6',
        hostname: 'db-old',
        row: { rowNumber: 6, ip: '10.0.0.6', hostname: 'db-new', appName: '核心系统', env: '生产' },
        conflicts: [{ field: 'hostname', collectedValue: 'db-old', importValue: 'db-new' }]
      }
    ],
    createdAt: '2026-12-21T00:00:00Z',
    ...overrides
  }
}

function mountDialog(role: Role = 'ENGINEER') {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ id: 'p1', roles: [role] })])
  const wrapper = mount(ImportInventoryDialog, {
    props: { modelValue: true, projectId: 'p1' },
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

async function selectFile(wrapper: VueWrapper, file: File) {
  const input = wrapper.find('input[type="file"]')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
}

describe('导入清单弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    inventoryImportApi.downloadTemplate.mockResolvedValue(new Blob(['xlsx']))
    inventoryImportApi.upload.mockResolvedValue(makeSummary())
    inventoryImportApi.apply.mockResolvedValue({
      id: 'imp-1',
      status: 'applied',
      createdHosts: 2,
      flaggedExtra: 2,
      resolvedConflicts: 1,
      importedBuckets: 1
    })
  })

  it('下载模板并上传清单展示四类统计', async () => {
    const { wrapper } = mountDialog()
    await flushPromises()

    await button(wrapper, '下载模板').trigger('click')
    await flushPromises()
    expect(inventoryImportApi.downloadTemplate).toHaveBeenCalled()
    expect(saveBlob).toHaveBeenCalledWith(expect.any(Blob), 'cma-inventory-template.xlsx')

    const file = new File(['ip,hostname'], 'inventory.csv', { type: 'text/csv' })
    await selectFile(wrapper, file)
    expect(wrapper.text()).toContain('inventory.csv')
    await button(wrapper, '上传并比对').trigger('click')
    await flushPromises()

    expect(inventoryImportApi.upload).toHaveBeenCalledWith('p1', file)
    const text = wrapper.text()
    expect(text).toContain('总行数 10')
    expect(text).toContain('对象存储桶 1')
    expect(text).toContain('已匹配 (4)')
    expect(text).toContain('清单有未采集 (2)')
    expect(text).toContain('已采集清单无 (2)')
    expect(text).toContain('字段冲突 (4)')
    expect(text).toContain('app-01')
  })

  it('字段冲突逐条单选并提交合并决策', async () => {
    const { wrapper } = mountDialog()
    await flushPromises()
    await selectFile(wrapper, new File(['a'], 'inventory.csv'))
    await button(wrapper, '上传并比对').trigger('click')
    await flushPromises()

    const conflictTab = wrapper.findAll('.el-tabs__item').find((item) => item.text().includes('字段冲突'))
    expect(conflictTab).toBeTruthy()
    await conflictTab!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('db-old')
    expect(wrapper.text()).toContain('db-new')

    const radioGroup = wrapper.findComponent({ name: 'ElRadioGroup' })
    expect(radioGroup.props('modelValue')).toBe('collected')
    radioGroup.vm.$emit('update:modelValue', 'import')
    await flushPromises()

    await button(wrapper, '确认合并').trigger('click')
    await flushPromises()

    expect(inventoryImportApi.apply).toHaveBeenCalledWith('p1', 'imp-1', [
      { key: 'row-6', field: 'hostname', choice: 'import' }
    ])
    expect(message.success).toHaveBeenCalledWith('清单已合并')
    expect(wrapper.emitted('applied')).toBeTruthy()
    expect(wrapper.text()).toContain('已合并')
    expect(wrapper.text()).toContain('新增主机 2')
    expect(wrapper.text()).toContain('对象存储桶 1')
  })

  it('非工程师角色上传与合并按钮置灰并提示无权限', async () => {
    const { wrapper } = mountDialog('PM')
    await flushPromises()
    await selectFile(wrapper, new File(['a'], 'inventory.csv'))
    const uploadButton = button(wrapper, '上传并比对')
    expect(uploadButton.attributes('disabled')).toBeDefined()
    expect(uploadButton.attributes('title')).toBe(DENIED_TITLE)

    inventoryImportApi.upload.mockResolvedValue(makeSummary())
    const engineer = mountDialog('ENGINEER')
    await flushPromises()
    await selectFile(engineer.wrapper, new File(['a'], 'inventory.csv'))
    await button(engineer.wrapper, '上传并比对').trigger('click')
    await flushPromises()
    engineer.session.archived = true
    await flushPromises()
    expect(button(engineer.wrapper, '确认合并').attributes('disabled')).toBeDefined()
  })
})
