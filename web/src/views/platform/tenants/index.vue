<!-- 租户管理（平台管理员）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">租户管理</h3>
        <div class="flex-c gap-2">
          <el-button @click="auditVisible = true">管理审计</el-button>
          <el-button type="primary" @click="openCreate">创建租户</el-button>
        </div>
      </div>

      <el-table v-loading="loading" :data="tenants" row-key="id">
        <el-table-column prop="name" label="租户名称" min-width="180" show-overflow-tooltip />
        <el-table-column label="租户标识" width="168">
          <template #default="{ row }">
            <el-tooltip :content="row.id">
              <el-button link type="primary" @click="copy(row.id)">{{ row.id.slice(0, 8) }} · 复制</el-button>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="管理员邮箱" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">{{ row.adminEmail || '—' }}</template>
        </el-table-column>
        <el-table-column label="激活状态" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.adminUserId" :type="row.adminActivated ? 'success' : 'info'" size="small">
              {{ row.adminActivated ? '已激活' : '待激活' }}
            </el-tag>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120" align="right">
          <template #default="{ row }">
            <el-button
              v-if="row.adminUserId && !row.adminActivated"
              link
              type="primary"
              :loading="resendingId === row.adminUserId"
              :disabled="!!resendingId && resendingId !== row.adminUserId"
              @click="resend(row)"
            >
              重发激活
            </el-button>
            <el-button v-else-if="!row.adminUserId" link type="primary" @click="openAssign(row)">
              设置管理员
            </el-button>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="loadError" description="租户加载失败">
            <el-button type="primary" @click="load">重试</el-button>
          </el-empty>
          <el-empty v-else description="暂无租户" />
        </template>
      </el-table>
    </el-card>

    <el-drawer v-model="auditVisible" title="管理审计" size="min(1000px, 96vw)">
      <AuditPanel v-if="auditVisible" management="platform" />
    </el-drawer>
    <el-dialog v-model="dialogVisible" :title="result ? '激活链接' : assigning ? '设置租户管理员' : '创建租户'" width="520px" @closed="resetDialog">
      <el-form v-if="!result" :model="form" label-width="96px" @submit.prevent="submit">
        <template v-if="assigning">
          <el-form-item label="租户名称">{{ assigning.name }}</el-form-item>
          <el-form-item label="账号来源">
            <el-radio-group v-model="existing" @change="fieldErrors = {}">
              <el-radio-button :value="false">新建账号</el-radio-button>
              <el-radio-button :value="true">已有服务方账号</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </template>
        <el-form-item v-else label="租户名称" :error="fieldErrors.name">
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item v-if="!existing" label="管理员姓名" :error="fieldErrors.adminName || fieldErrors.name">
          <el-input v-model="form.adminName" maxlength="64" />
        </el-form-item>
        <el-form-item label="管理员邮箱" :error="fieldErrors.adminEmail || fieldErrors.email">
          <el-input v-model="form.adminEmail" maxlength="255" />
        </el-form-item>
      </el-form>
      <el-form v-else label-width="96px">
        <el-form-item v-for="line in result.lines" :key="line.label" :label="line.label">
          {{ line.value }}
        </el-form-item>
        <el-form-item label="租户标识">
          <span>{{ result.tenantId }}</span>
          <el-button link type="primary" class="ml-2" @click="copy(result.tenantId)">复制标识</el-button>
        </el-form-item>
        <el-form-item label="激活链接">
          <el-input :model-value="result.activationUrl" readonly>
            <template #append>
              <el-button @click="copy(result.activationUrl)">复制</el-button>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item v-if="!result.mailSent">
          <el-tag type="warning" size="small">邮件未发送</el-tag>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">{{ result ? '完成' : '取消' }}</el-button>
        <el-button v-if="!result" type="primary" :loading="saving" :disabled="!canSubmit" @click="submit">
          {{ assigning ? '确认设置' : '创建' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, reactive, ref } from 'vue'
  import dayjs from 'dayjs'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { activationLink, copy } from '@/utils/activation'
  import { extractFieldErrors } from '@/api/error'
  import { platformAdminApi, type PlatformTenant } from '@/api/admin'

  import AuditPanel from '@/views/project/AuditPanel.vue'

  const auditVisible = ref(false)
  interface ResultView {
    tenantId: string
    lines: { label: string; value: string }[]
    activationUrl: string
    mailSent: boolean
  }

  const tenants = ref<PlatformTenant[]>([])
  const loading = ref(false)
  const loadError = ref(false)
  const dialogVisible = ref(false)
  const saving = ref(false)
  const resendingId = ref<string | null>(null)
  const result = ref<ResultView | null>(null)
  const fieldErrors = ref<Record<string, string>>({})
  const assigning = ref<PlatformTenant | null>(null)
  const existing = ref(false)
  const form = reactive({ name: '', adminName: '', adminEmail: '' })

  const canSubmit = computed(
    () => (!!assigning.value || !!form.name.trim()) && (existing.value || !!form.adminName.trim()) && !!form.adminEmail.trim()
  )

  async function load() {
    loading.value = true
    loadError.value = false
    try {
      tenants.value = (await platformAdminApi.listTenants()) ?? []
    } catch {
      loadError.value = true
      tenants.value = []
    } finally {
      loading.value = false
    }
  }

  onMounted(load)

  function openCreate() {
    resetDialog()
    dialogVisible.value = true
  }

  function openAssign(row: PlatformTenant) {
    resetDialog()
    assigning.value = row
    dialogVisible.value = true
  }

  function resetDialog() {
    assigning.value = null
    existing.value = false
    form.name = ''
    form.adminName = ''
    form.adminEmail = ''
    fieldErrors.value = {}
    result.value = null
    saving.value = false
  }

  async function submit() {
    if (saving.value || !canSubmit.value) return
    saving.value = true
    fieldErrors.value = {}
    try {
      if (assigning.value) {
        const id = assigning.value.id
        const email = form.adminEmail.trim()
        const delivery = await platformAdminApi.assignAdmin(id, {
          email, existing: existing.value, name: existing.value ? undefined : form.adminName.trim()
        })
        if (delivery.activationUrl) {
          result.value = {
            tenantId: id,
            lines: [{ label: '管理员邮箱', value: email }],
            activationUrl: activationLink(delivery.activationUrl),
            mailSent: !!delivery.mailSent
          }
        } else {
          ElMessage.success('已设置租户管理员')
          dialogVisible.value = false
        }
        await load()
        return
      }
      const created = await platformAdminApi.createTenant({
        name: form.name.trim(),
        adminName: form.adminName.trim(),
        adminEmail: form.adminEmail.trim()
      })
      result.value = {
        tenantId: created.tenantId,
        lines: [
          { label: '租户名称', value: created.tenantName },
          { label: '管理员邮箱', value: created.admin.email }
        ],
        activationUrl: activationLink(created.activationUrl),
        mailSent: created.mailSent
      }
      await load()
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
    } finally {
      saving.value = false
    }
  }

  async function resend(row: PlatformTenant) {
    if (!row.adminUserId || resendingId.value) return
    resendingId.value = row.adminUserId
    try {
      const res = await platformAdminApi.resendTenantAdminActivation(row.id, row.adminUserId)
      result.value = {
        tenantId: row.id,
        lines: [{ label: '管理员邮箱', value: row.adminEmail || '—' }],
        activationUrl: activationLink(res.activationUrl),
        mailSent: res.mailSent
      }
      dialogVisible.value = true
      await load()
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      resendingId.value = null
    }
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>
