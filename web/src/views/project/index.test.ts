import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import { makeMember, makeProject } from '@/test/factories'
import { DENIED_TITLE, vPerm } from '@/directives/perm'
import type { Role } from '@/types/role'

const auditApi = vi.hoisted(() => ({ list: vi.fn(), exportCsv: vi.fn() }))
const saveBlob = vi.hoisted(() => vi.fn())
vi.mock('@/api/audit', () => ({ auditApi }))
vi.mock('@/utils/download', () => ({ saveBlob }))
const projectApi = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  detail: vi.fn(),
  update: vi.fn(),
  archive: vi.fn(),
  unarchive: vi.fn(),
  members: vi.fn(),
  invite: vi.fn(),
  updateRoles: vi.fn(),
  removeMember: vi.fn()
}))
const message = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())

vi.mock('@/api/projects', () => ({ projectApi }))
vi.mock('element-plus/es/components/message/index', () => ({ ElMessage: message }))
vi.mock('element-plus/es/components/message-box/index', () => ({ ElMessageBox: { confirm } }))

import ProjectView from './index.vue'
import { useSession } from '@/stores/session'

function mountProject(role: Role, overrides: Parameters<typeof makeProject>[0] = {}) {
  setActivePinia(createPinia())
  const session = useSession()
  session.setProjects([makeProject({ roles: [role], ...overrides })])
  const wrapper = mount(ProjectView, {
    global: { directives: { perm: vPerm, loading: ElLoadingDirective } }
  })
  return { wrapper, session }
}

function button(wrapper: VueWrapper, text: string) {
  const found = wrapper.findAll('button').find((item) => item.text().includes(text))
  if (!found) throw new Error(`未找到按钮：${text}`)
  return found
}

async function openTab(wrapper: VueWrapper, title: string) {
  const tab = wrapper.findAll('.el-tabs__item').find((item) => item.text() === title)
  if (!tab) throw new Error(`未找到页签：${title}`)
  await tab.trigger('click')
  await flushPromises()
}

describe('项目设置页的按钮与页签权限（PRD 2.1、PJ-04）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    projectApi.members.mockResolvedValue([makeMember({ userId: 'u1', roles: ['ENGINEER'] })])
    projectApi.update.mockResolvedValue(makeProject({ roles: ['PM'] }))
    projectApi.archive.mockResolvedValue(makeProject({ roles: ['PM'], status: 'archived' }))
    projectApi.unarchive.mockResolvedValue(makeProject({ roles: ['PM'] }))
    projectApi.invite.mockResolvedValue({ member: makeMember(), inviteUrl: null, mailSent: true })
    projectApi.removeMember.mockResolvedValue(undefined)
    confirm.mockResolvedValue({})
  })

  it('归档项目可按操作和日期查审计并导出同范围数据，客户不可见', async () => {
    const { wrapper } = mountProject('PM', { status: 'archived', retentionDays: 180 })
    expect(wrapper.text()).toContain('180 天')
    auditApi.list.mockResolvedValue({
      items: [{
        id: 'a1', createdAt: '2026-12-16T01:02:03Z', action: 'AGENT_CONTROL', actionLabel: '控制 Agent',
        actor: 'u-1', actorLabel: '张三', target: 'host-1', targetLabel: '主机 app-01',
        detailSummary: '操作：停止采集；主机 IP：10.0.0.5'
      }],
      total: 24
    })
    const blob = new Blob(['csv'])
    auditApi.exportCsv.mockResolvedValue(blob)
    await openTab(wrapper, '审计日志')
    const panel = wrapper.getComponent({ name: 'AuditPanel' })
    panel.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'AGENT_CONTROL')
    panel.getComponent({ name: 'ElDatePicker' }).vm.$emit('update:modelValue', [new Date(2026, 1, 1), new Date(2026, 1, 2)])
    await flushPromises()
    const filters = { action: 'AGENT_CONTROL', from: new Date(2026, 1, 1).toISOString(), to: new Date(2026, 1, 3).toISOString() }
    expect(auditApi.list).toHaveBeenLastCalledWith('p1', { ...filters, page: 1, size: 20 })
    expect(panel.text()).toContain('张三')
    expect(panel.text()).toContain('控制 Agent')
    expect(panel.text()).toContain('主机 app-01')
    expect(panel.text()).toContain('操作：停止采集；主机 IP：10.0.0.5')
    expect(panel.text()).not.toContain('host-1')
    expect(panel.text()).not.toContain('u-1')
    await button(wrapper, '导出 CSV').trigger('click')
    await flushPromises()
    expect(auditApi.exportCsv).toHaveBeenCalledWith('p1', filters)
    expect(saveBlob).toHaveBeenCalledWith(blob, 'audit-logs.csv')
    expect(mountProject('CUSTOMER').wrapper.text()).not.toContain('审计日志')
  })

  it('项目经理可保存、归档并管理成员', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()

    expect(button(wrapper, '保存').attributes('disabled')).toBeUndefined()
    expect(button(wrapper, '归档').attributes('disabled')).toBeUndefined()
    expect(projectApi.members).toHaveBeenCalledWith('p1')

    await openTab(wrapper, '成员')
    expect(wrapper.text()).toContain('member@example.com')
    expect(button(wrapper, '邀请成员').attributes('disabled')).toBeUndefined()
    expect(button(wrapper, '移除').attributes('disabled')).toBeUndefined()
  })

  it('客户角色按钮置灰并提示无权限，成员页签不请求接口', async () => {
    const { wrapper } = mountProject('CUSTOMER')
    await flushPromises()

    const save = button(wrapper, '保存')
    expect(save.attributes('disabled')).toBeDefined()
    expect(save.attributes('title')).toBe(DENIED_TITLE)
    const archive = button(wrapper, '归档')
    expect(archive.attributes('disabled')).toBeDefined()
    expect(archive.attributes('title')).toBe(DENIED_TITLE)
    expect(projectApi.members).not.toHaveBeenCalled()

    await openTab(wrapper, '成员')
    expect(wrapper.text()).toContain('当前角色无此权限')
  })

  it('归档项目只读，仅保留取消归档', async () => {
    const { wrapper } = mountProject('PM', { status: 'archived', archivedAt: '2026-12-16T00:00:00Z' })
    await flushPromises()

    expect(button(wrapper, '保存').attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').some((item) => item.text().includes('归档') && !item.text().includes('取消'))).toBe(false)
    const unarchive = button(wrapper, '取消归档')
    expect(unarchive.attributes('disabled')).toBeUndefined()

    await unarchive.trigger('click')
    await flushPromises()
    expect(projectApi.unarchive).toHaveBeenCalledWith('p1')
    expect(useSession().archived).toBe(false)
  })

  it('保存提交编辑后的项目信息', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()
    const inputs = wrapper.findAll('input')
    await inputs[0].setValue('新项目名称')
    await button(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(projectApi.update).toHaveBeenCalledWith('p1', expect.objectContaining({ name: '新项目名称' }))
    expect(message.success).toHaveBeenCalled()
  })

  it('归档需二次确认，取消时不调用接口', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()
    confirm.mockRejectedValueOnce(new Error('cancel'))
    await button(wrapper, '归档').trigger('click')
    await flushPromises()
    expect(projectApi.archive).not.toHaveBeenCalled()

    confirm.mockResolvedValueOnce({})
    await button(wrapper, '归档').trigger('click')
    await flushPromises()
    expect(projectApi.archive).toHaveBeenCalledWith('p1')
    expect(useSession().archived).toBe(true)
  })

  it('移除成员需二次确认并刷新列表', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()
    await openTab(wrapper, '成员')
    await button(wrapper, '移除').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalled()
    expect(projectApi.removeMember).toHaveBeenCalledWith('p1', 'u1')
    expect(projectApi.members).toHaveBeenCalledTimes(2)
  })

  it('邀请成员成功后展示设置密码链接', async () => {
    projectApi.invite.mockResolvedValue({
      member: makeMember({ userId: 'u2', email: 'new@example.com', activated: false }),
      inviteUrl: 'https://console/invitations/tok',
      mailSent: false
    })
    const { wrapper } = mountProject('PM')
    await flushPromises()
    await openTab(wrapper, '成员')
    await button(wrapper, '邀请成员').trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.el-dialog')
    expect(dialog.exists()).toBe(true)
    await dialog.find('input').setValue('new@example.com')
    await flushPromises()

    const inviteButton = wrapper.findAll('button').find((item) => item.text() === '邀请')
    await inviteButton?.trigger('click')
    await flushPromises()

    expect(projectApi.invite).toHaveBeenCalledWith('p1', { email: 'new@example.com', roles: ['CUSTOMER'] })
    const link = wrapper
      .findAll('input')
      .map((item) => (item.element as HTMLInputElement).value)
      .find((value) => value === 'https://console/invitations/tok')
    expect(link).toBe('https://console/invitations/tok')
    expect(wrapper.text()).toContain('邮件未发送')
  })

  it('编辑多选只在保存时提交，失去项目经理角色后刷新本人权限', async () => {
    const { wrapper, session } = mountProject('PM')
    session.userId = 'u1'
    await flushPromises()
    await openTab(wrapper, '成员')
    const select = wrapper.getComponent({ name: 'ProjectRoleSelect' })
    select.vm.$emit('update:modelValue', ['ENGINEER', 'ARCHITECT'])
    await flushPromises()
    expect(projectApi.updateRoles).not.toHaveBeenCalled()
    projectApi.updateRoles.mockResolvedValue(makeMember({ roles: ['ENGINEER', 'ARCHITECT'] }))
    const row = (select.element as HTMLElement).closest('tr')!
    row.querySelector<HTMLButtonElement>('button.el-button--primary')!.click()
    await flushPromises()
    expect(projectApi.updateRoles).toHaveBeenCalledWith('p1', 'u1', ['ENGINEER', 'ARCHITECT'])
    expect(session.can('ADJUST')).toBe(true)
    expect(session.can('TASK')).toBe(true)
    expect(session.can('MEMBER')).toBe(false)
    expect(session.currentProject?.roles).toEqual(['ENGINEER', 'ARCHITECT'])
  })

  it('选空不能保存，更新失败恢复已保存角色', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()
    await openTab(wrapper, '成员')
    const select = wrapper.getComponent({ name: 'ProjectRoleSelect' })
    select.vm.$emit('update:modelValue', [])
    await flushPromises()
    const save = () => (select.element as HTMLElement).closest('tr')!.querySelector<HTMLButtonElement>('button.el-button--primary')!
    expect(save().disabled).toBe(true)
    select.vm.$emit('update:modelValue', ['PM'])
    projectApi.updateRoles.mockRejectedValueOnce(new Error('保存失败'))
    await flushPromises()
    save().click()
    await flushPromises()
    expect(select.props('modelValue')).toEqual(['ENGINEER'])
  })

  it('邀请时可选择三个服务方角色，客户与服务方互斥', async () => {
    const { wrapper } = mountProject('PM')
    await flushPromises()
    await openTab(wrapper, '成员')
    await button(wrapper, '邀请成员').trigger('click')
    await flushPromises()
    const dialog = wrapper.find('.el-dialog')
    await dialog.get('input').setValue('service@example.org')
    const roleSelect = wrapper.findAllComponents({ name: 'ProjectRoleSelect' }).at(-1)!
    const select = roleSelect.getComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', ['CUSTOMER', 'ENGINEER'])
    await flushPromises()
    expect(roleSelect.props('modelValue')).toEqual(['ENGINEER'])
    select.vm.$emit('update:modelValue', ['ENGINEER', 'CUSTOMER'])
    await flushPromises()
    expect(roleSelect.props('modelValue')).toEqual(['CUSTOMER'])
    select.vm.$emit('update:modelValue', ['CUSTOMER', 'PM', 'ARCHITECT', 'ENGINEER'])
    await flushPromises()
    await dialog.findAll('button').find(b => b.text() === '邀请')!.trigger('click')
    await flushPromises()
    expect(projectApi.invite).toHaveBeenCalledWith('p1', {
      email: 'service@example.org', roles: ['ENGINEER', 'ARCHITECT', 'PM']
    })
  })

  it('权限矩阵按 PRD 2.1 展示四个角色', async () => {
    const { wrapper } = mountProject('ARCHITECT')
    await flushPromises()
    await openTab(wrapper, '权限矩阵')
    const text = wrapper.text()
    expect(text).toContain('管理项目与成员')
    expect(text).toContain('交付工程师')
    expect(text).toContain('迁移架构师')
    expect(text).toContain('项目经理')
    expect(text).toContain('客户')
    // 架构师不能管理项目与成员
    const rows = wrapper.findAll('.el-table__row')
    const memberRow = rows.find((row) => row.text().includes('管理项目与成员'))
    expect(memberRow?.text()).toContain('—')
  })
})
