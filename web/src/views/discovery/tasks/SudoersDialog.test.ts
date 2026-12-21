import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'

const hostApi = vi.hoisted(() => ({
  list: vi.fn(),
  detail: vi.fn(),
  filters: vi.fn(),
  sudoers: vi.fn()
}))
const saveText = vi.hoisted(() => vi.fn())
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/api/hosts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/hosts')>()
  return { ...actual, hostApi }
})
vi.mock('@/utils/download', () => ({ saveText, saveBlob: vi.fn() }))
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

import SudoersDialog from './SudoersDialog.vue'

function mountDialog() {
  return mount(SudoersDialog, {
    props: { modelValue: true, projectId: 'p1' },
    global: { directives: { loading: ElLoadingDirective } }
  })
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

describe('sudoers 片段弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    hostApi.sudoers.mockResolvedValue('Cmnd_Alias CMA_READONLY = /usr/sbin/ss -tunap\n<cma_user> ALL=(root) NOPASSWD: CMA_READONLY\n')
  })

  it('加载并展示 sudoers 片段，支持下载', async () => {
    const wrapper = mountDialog()
    await flushPromises()

    expect(hostApi.sudoers).toHaveBeenCalledWith('p1')
    const textarea = wrapper.find<HTMLTextAreaElement>('textarea')
    expect(textarea.element.value).toContain('CMA_READONLY')

    await button(wrapper, '下载').trigger('click')
    expect(saveText).toHaveBeenCalledWith(
      expect.stringContaining('CMA_READONLY'),
      'cma-readonly.sudoers'
    )
  })

  it('加载失败展示重试并可恢复', async () => {
    hostApi.sudoers.mockRejectedValueOnce(new Error('forbidden'))
    const wrapper = mountDialog()
    await flushPromises()
    expect(wrapper.text()).toContain('加载失败')

    hostApi.sudoers.mockResolvedValueOnce('CMA_READONLY')
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.find<HTMLTextAreaElement>('textarea').element.value).toBe('CMA_READONLY')
  })
})
