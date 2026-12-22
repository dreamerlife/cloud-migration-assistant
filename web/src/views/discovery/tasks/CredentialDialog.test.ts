import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'

const credentialApi = vi.hoisted(() => ({ list: vi.fn(), save: vi.fn() }))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/api/credentials', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/credentials')>()
  return { ...actual, credentialApi }
})
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

import CredentialDialog from './CredentialDialog.vue'

function mountDialog(method: 'ssh' | 'winrm' | 'cloud_api' = 'ssh', nodeId = 'n1') {
  const wrapper = mount(CredentialDialog, {
    props: { modelValue: true, projectId: 'p1', nodeId, method }
  })
  return wrapper
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

async function fillBasics(wrapper: VueWrapper, alias = 'prod-ssh', username = 'readonly') {
  await wrapper.find('input[placeholder="prod-ssh"]').setValue(alias)
  await wrapper.find('input[placeholder="readonly"]').setValue(username)
}

describe('录入凭据弹窗', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    credentialApi.save.mockResolvedValue({
      alias: 'prod-ssh',
      type: 'ssh_password',
      nodeId: 'n1',
      autoDelete: false,
      createdAt: '2026-12-17T00:00:00Z',
      updatedAt: '2026-12-17T00:00:00Z'
    })
  })

  it('校验必填项，未填写时不提交', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('请填写凭据别名'))
    expect(wrapper.text()).toContain('请填写用户名')
    expect(wrapper.text()).toContain('请填写密码')
  })

  it('提交 SSH 密码凭据，明文只进入请求且提交后清空', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await fillBasics(wrapper)
    const password = wrapper.find<HTMLInputElement>('input[type="password"]')
    await password.setValue('secret-password')

    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).toHaveBeenCalledWith('p1', {
      alias: 'prod-ssh',
      nodeId: 'n1',
      type: 'ssh_password',
      username: 'readonly',
      secret: 'secret-password',
      autoDelete: false
    })
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([false])
    expect(wrapper.emitted('saved')).toBeTruthy()
    expect(localStorage.length).toBe(0)
    expect(wrapper.find<HTMLInputElement>('input[type="password"]').element.value).toBe('')
  })

  it('持续采样模式关闭并置灰自动删除，提交 autoDelete=false', async () => {
    const wrapper = mount(CredentialDialog, {
      props: { modelValue: true, projectId: 'p1', nodeId: 'n1', method: 'ssh', sampling: true }
    })
    await flushPromises()
    expect(wrapper.find('.el-switch').classes()).toContain('is-disabled')
    await fillBasics(wrapper)
    await wrapper.find('input[type="password"]').setValue('secret-password')
    await button(wrapper, '保存').trigger('click')
    await flushPromises()
    expect(credentialApi.save).toHaveBeenCalledWith(
      'p1',
      expect.objectContaining({ autoDelete: false, alias: 'prod-ssh' })
    )
  })

  it('SSH 私钥类型提交私钥与口令', async () => {
    const wrapper = mountDialog()
    await flushPromises()
    await fillBasics(wrapper)
    const typeGroup = wrapper.findAllComponents({ name: 'ElRadioGroup' })[0]
    typeGroup.vm.$emit('update:modelValue', 'ssh_key')
    await flushPromises()

    await wrapper.find('textarea').setValue('-----BEGIN OPENSSH PRIVATE KEY-----')
    const passphrase = wrapper.find<HTMLInputElement>('input[type="password"]')
    await passphrase.setValue('key-passphrase')
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).toHaveBeenCalledWith('p1', {
      alias: 'prod-ssh',
      nodeId: 'n1',
      type: 'ssh_key',
      username: 'readonly',
      secret: '-----BEGIN OPENSSH PRIVATE KEY-----',
      passphrase: 'key-passphrase',
      autoDelete: false
    })
    expect(localStorage.length).toBe(0)
  })

  it('WinRM 方式固定提交 winrm_password 类型', async () => {
    const wrapper = mountDialog('winrm')
    await flushPromises()
    await fillBasics(wrapper)
    await wrapper.find<HTMLInputElement>('input[type="password"]').setValue('winrm-secret')
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).toHaveBeenCalledWith('p1', expect.objectContaining({ type: 'winrm_password' }))
  })

  it('云 API 凭据提交 AccessKey/SecretKey，明文只进请求并立即清空', async () => {
    credentialApi.save.mockResolvedValue({
      alias: 'ro-ak',
      type: 'cloud_ak_sk',
      nodeId: 'n1',
      autoDelete: false,
      createdAt: '2026-12-17T00:00:00Z',
      updatedAt: '2026-12-17T00:00:00Z'
    })
    const wrapper = mountDialog('cloud_api')
    await flushPromises()

    await wrapper.find('input[placeholder="prod-ssh"]').setValue('ro-ak')
    await wrapper.find('input[placeholder="AccessKey"]').setValue('LTAI-readonly')
    await wrapper.find<HTMLInputElement>('input[type="password"]').setValue('secret-key-value')
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).toHaveBeenCalledWith('p1', {
      alias: 'ro-ak',
      nodeId: 'n1',
      type: 'cloud_ak_sk',
      username: 'LTAI-readonly',
      secret: 'secret-key-value',
      autoDelete: false
    })
    expect(wrapper.find<HTMLInputElement>('input[type="password"]').element.value).toBe('')
    expect(localStorage.length).toBe(0)
  })

  it('云 API 凭据必填校验提示 AccessKey 与 SecretKey', async () => {
    const wrapper = mountDialog('cloud_api')
    await flushPromises()
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(credentialApi.save).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('请填写 AccessKey'))
    expect(wrapper.text()).toContain('请填写 SecretKey')
  })
})
