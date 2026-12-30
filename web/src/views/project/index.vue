<!-- 项目设置：项目信息、归档、成员与权限矩阵（T1-11，需求 PJ-01 ~ PJ-04）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">项目设置</h3>
        <div class="flex-c gap-2">
          <el-tag v-if="roleName" size="small">{{ roleName }}</el-tag>
          <el-tag v-if="session.archived" size="small" type="warning">已归档</el-tag>
        </div>
      </div>

      <el-tabs v-model="tab">
        <!-- ========== 项目信息 ========== -->
        <el-tab-pane label="项目信息" name="info">
          <el-form :model="form" label-width="96px" class="info-form">
            <el-form-item label="项目名称" :error="fieldErrors.name">
              <el-input v-model="form.name" maxlength="128" :disabled="!canEdit" />
            </el-form-item>
            <el-form-item label="客户名称" :error="fieldErrors.customer">
              <el-input v-model="form.customer" maxlength="128" :disabled="!canEdit" />
            </el-form-item>
            <el-form-item label="目标云" :error="fieldErrors.clouds">
              <el-select v-model="form.clouds" multiple class="w-full" :disabled="!canEdit">
                <el-option v-for="cloud in CLOUDS" :key="cloud.code" :label="cloud.label" :value="cloud.code" />
              </el-select>
            </el-form-item>
            <el-form-item label="开始日期" :error="fieldErrors.startDate">
              <el-date-picker
                v-model="form.startDate"
                type="date"
                value-format="YYYY-MM-DD"
                class="w-full"
                :disabled="!canEdit"
              />
            </el-form-item>
            <el-form-item label="结束日期" :error="fieldErrors.endDate">
              <el-date-picker
                v-model="form.endDate"
                type="date"
                value-format="YYYY-MM-DD"
                class="w-full"
                :disabled="!canEdit"
              />
            </el-form-item>
            <el-form-item label="数据保留期">
              {{ session.currentProject?.retentionDays == null ? '—' : session.currentProject.retentionDays + ' 天' }}
            </el-form-item>
            <el-form-item v-if="session.archived" label="归档时间">
              <span>{{ session.currentProject?.archivedAt ?? '—' }}</span>
            </el-form-item>
          </el-form>
          <div class="flex-c gap-2">
            <el-button
              type="primary"
              :loading="saving"
              :disabled="!canEdit || !canSubmit"
              :title="canEdit ? '' : DENIED_TITLE"
              @click="save"
            >
              保存
            </el-button>
            <el-button v-if="!session.archived" v-perm="'MEMBER'" type="warning" plain @click="archive">
              归档
            </el-button>
            <el-button
              v-else
              type="primary"
              plain
              :disabled="!session.roleCan('MEMBER')"
              :title="session.roleCan('MEMBER') ? '' : DENIED_TITLE"
              @click="unarchive"
            >
              取消归档
            </el-button>
          </div>
        </el-tab-pane>

        <!-- ========== 成员 ========== -->
        <el-tab-pane label="成员" name="members">
          <el-empty v-if="!session.roleCan('MEMBER')" description="当前角色无此权限" />
          <template v-else>
            <div class="flex-cb mb-3">
              <span />
              <el-button v-perm="'MEMBER'" type="primary" @click="openInvite">邀请成员</el-button>
            </div>
            <el-table v-loading="membersLoading" :data="members">
              <el-table-column prop="name" label="姓名" min-width="140" />
              <el-table-column prop="email" label="邮箱" min-width="200" />
              <el-table-column label="角色" width="160">
                <template #default="{ row }">
                  <el-select
                    :model-value="row.role"
                    :disabled="!session.can('MEMBER')"
                    @change="(value: Role) => changeRole(row, value)"
                  >
                    <el-option v-for="role in ROLES" :key="role" :label="ROLE_NAME[role]" :value="role"
                      :disabled="role !== 'CUSTOMER' && !row.serviceEligible" />
                  </el-select>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="120">
                <template #default="{ row }">
                  <el-tag :type="row.activated ? 'success' : 'info'" size="small">
                    {{ row.activated ? '已激活' : '待设置密码' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="100" align="right">
                <template #default="{ row }">
                  <el-button v-perm="'MEMBER'" link type="danger" @click="removeMember(row)">移除</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <el-empty description="暂无成员" />
              </template>
            </el-table>
          </template>
        </el-tab-pane>

        <!-- ========== 权限矩阵 ========== -->
        <el-tab-pane label="权限矩阵" name="matrix">
          <el-table :data="matrix" border>
            <el-table-column prop="name" label="操作" min-width="260" />
            <el-table-column v-for="role in ROLES" :key="role" :label="ROLE_NAME[role]" align="center" width="120">
              <template #header>
                {{ ROLE_NAME[role] }}
                <el-tag v-if="session.role === role" size="small" class="ml-1">当前</el-tag>
              </template>
              <template #default="{ row }">
                <el-icon v-if="row.roles[role]" color="var(--el-color-success)"><IconCheck /></el-icon>
                <span v-else>—</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
        <el-tab-pane v-if="session.can('WORKBENCH')" name="audit" label="审计日志">
          <AuditPanel v-if="tab === 'audit'" :key="session.projectId" :project-id="session.projectId" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- ========== 邀请成员 ========== -->
    <el-dialog v-model="inviteVisible" title="邀请成员" width="480px">
      <el-form :model="inviteForm" label-width="96px">
        <el-form-item label="邮箱" :error="inviteErrors.email">
          <el-input v-model="inviteForm.email" :disabled="!!inviteResult" />
        </el-form-item>
        <el-form-item label="角色" :error="inviteErrors.role">
          <el-select v-model="inviteForm.role" class="w-full" :disabled="!!inviteResult">
            <el-option v-for="role in ROLES" :key="role" :label="ROLE_NAME[role]" :value="role" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="inviteResult?.inviteUrl" label="租户标识">
          <el-input :model-value="session.tenantId" readonly>
            <template #append><el-button @click="copy(session.tenantId)">复制</el-button></template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="inviteResult?.inviteUrl" label="设置密码链接">
          <el-input :model-value="inviteResult.inviteUrl" readonly>
            <template #append>
              <el-button @click="copy(inviteResult.inviteUrl)">复制</el-button>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="inviteResult && !inviteResult.mailSent">
          <el-tag type="warning" size="small">邮件未发送</el-tag>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="closeInvite">{{ inviteResult ? '完成' : '取消' }}</el-button>
        <el-button
          v-if="!inviteResult"
          type="primary"
          :loading="inviting"
          :disabled="!inviteForm.email.trim()"
          @click="invite"
        >
          邀请
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { ElMessageBox } from 'element-plus/es/components/message-box/index'
  import AuditPanel from './AuditPanel.vue'
  import IconCheck from '~icons/ri/check-line'
  import { projectApi, type InviteResult, type Member, type ProjectPayload } from '@/api/projects'
  import { activationLink, copy } from '@/utils/activation'
  import { extractFieldErrors } from '@/api/error'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'
  import { CLOUDS, PERMS, PERM_NAME, PERM_ORDER, ROLES, ROLE_NAME, type Role } from '@/types/role'

  const session = useSession()
  const tab = ref('info')

  const roleName = computed(() => (session.role ? ROLE_NAME[session.role] : ''))
  const canEdit = computed(() => session.can('MEMBER'))

  // ---------- 项目信息 ----------
  const form = reactive<ProjectPayload>({ name: '', customer: '', clouds: [], startDate: '', endDate: '' })
  const fieldErrors = ref<Record<string, string>>({})
  const saving = ref(false)

  const canSubmit = computed(
    () =>
      !!form.name.trim() &&
      !!form.customer.trim() &&
      form.clouds.length > 0 &&
      !!form.startDate &&
      !!form.endDate &&
      form.endDate >= form.startDate
  )

  function fillForm() {
    const project = session.currentProject
    fieldErrors.value = {}
    if (!project) return
    form.name = project.name
    form.customer = project.customer
    form.clouds = [...project.clouds]
    form.startDate = project.startDate
    form.endDate = project.endDate
  }

  async function save() {
    if (!session.projectId || saving.value || !canSubmit.value) return
    saving.value = true
    fieldErrors.value = {}
    try {
      const updated = await projectApi.update(session.projectId, {
        name: form.name.trim(),
        customer: form.customer.trim(),
        clouds: [...form.clouds],
        startDate: form.startDate,
        endDate: form.endDate
      })
      session.syncProject(updated)
      fillForm()
      ElMessage.success('已保存')
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '保存失败')
    } finally {
      saving.value = false
    }
  }

  async function archive() {
    if (!session.projectId) return
    const confirmed = await ElMessageBox.confirm('确认归档该项目？', '归档项目', { type: 'warning' })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    try {
      session.syncProject(await projectApi.archive(session.projectId))
      ElMessage.success('项目已归档')
    } catch {
      // 错误提示由请求层统一给出
    }
  }

  async function unarchive() {
    if (!session.projectId) return
    try {
      session.syncProject(await projectApi.unarchive(session.projectId))
      ElMessage.success('已取消归档')
    } catch {
      // 错误提示由请求层统一给出
    }
  }

  // ---------- 成员 ----------
  const members = ref<Member[]>([])
  const membersLoading = ref(false)

  async function loadMembers() {
    if (!session.projectId || !session.roleCan('MEMBER')) {
      members.value = []
      return
    }
    membersLoading.value = true
    try {
      members.value = await projectApi.members(session.projectId)
    } finally {
      membersLoading.value = false
    }
  }

  async function changeRole(row: Member, role: Role) {
    if (!session.projectId || role === row.role) return
    const previous = row.role
    try {
      const updated = await projectApi.updateRole(session.projectId, row.userId, role)
      Object.assign(row, updated)
      ElMessage.success('角色已更新')
    } catch {
      row.role = previous
    }
  }

  async function removeMember(row: Member) {
    if (!session.projectId) return
    const confirmed = await ElMessageBox.confirm(`确认移除 ${row.name || row.email}？`, '移除成员', { type: 'warning' })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    try {
      await projectApi.removeMember(session.projectId, row.userId)
      await loadMembers()
      ElMessage.success('成员已移除')
    } catch {
      // 错误提示由请求层统一给出
    }
  }

  const inviteVisible = ref(false)
  const inviting = ref(false)
  const inviteResult = ref<InviteResult | null>(null)
  const inviteErrors = ref<Record<string, string>>({})
  const inviteForm = reactive<{ email: string; role: Role }>({ email: '', role: 'CUSTOMER' })

  function openInvite() {
    inviteForm.email = ''
    inviteForm.role = 'CUSTOMER'
    inviteErrors.value = {}
    inviteResult.value = null
    inviteVisible.value = true
  }

  function closeInvite() {
    inviteVisible.value = false
    inviteResult.value = null
  }

  async function invite() {
    if (!session.projectId || inviting.value) return
    inviting.value = true
    inviteErrors.value = {}
    try {
      const result = await projectApi.invite(session.projectId, {
        email: inviteForm.email.trim(),
        role: inviteForm.role
      })
      inviteResult.value = result.inviteUrl ? { ...result, inviteUrl: activationLink(result.inviteUrl) } : result
      await loadMembers()
    } catch (error) {
      inviteErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '邀请失败')
    } finally {
      inviting.value = false
    }
  }

  // ---------- 权限矩阵（PRD 2.1） ----------
  const matrix = PERM_ORDER.map((perm) => ({
    perm,
    name: PERM_NAME[perm],
    roles: Object.fromEntries(ROLES.map((role) => [role, PERMS[perm].includes(role)])) as Record<Role, boolean>
  }))

  watch(
    () => session.projectId,
    () => {
      if (tab.value === 'audit' && !session.can('WORKBENCH')) tab.value = 'info'
      fillForm()
      loadMembers()
    },
    { immediate: true }
  )
</script>

<style scoped lang="scss">
  .info-form {
    max-width: 560px;
  }
</style>
