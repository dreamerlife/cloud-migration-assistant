import { afterEach, expect, it, vi } from 'vitest'
import { activationLink, copy } from './activation'

const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))

afterEach(() => {
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})

it('链接保留已配置地址，空配置由当前控制台补全', () => {
  expect(activationLink('/invitations/example')).toBe(window.location.origin + '/invitations/example')
  expect(activationLink('https://example.org/invitations/example')).toBe('https://example.org/invitations/example')
})

it('剪贴板不可用或被拒绝时不误报成功', async () => {
  vi.stubGlobal('navigator', {})
  await copy('示例')
  const writeText = vi.fn().mockRejectedValueOnce(new Error('denied')).mockResolvedValueOnce(undefined)
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  await copy('示例')
  expect(message.error).toHaveBeenCalledTimes(2)
  expect(message.success).not.toHaveBeenCalled()
  await copy('示例')
  expect(message.success).toHaveBeenCalledTimes(1)
})
