<!-- 账号管理（租户管理员）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">账号管理</h3>
        <div class="flex-c gap-2">
          <el-button @click="auditVisible = true">管理审计</el-button>
          <el-button type="primary" @click="openCreate">开通服务方账号</el-button>
        </div>
      </div>

      <el-table v-loading="loading" :data="accounts" row-key="id">
        <el-table-column prop="name" label="姓名" min-width="140" show-overflow-tooltip />
        <el-table-column prop="email" label="邮箱" min-width="220" show-overflow-tooltip />
        <el-table-column label="身份" width="120">
          <template #default="{ row }">
            {{ row.adminLevel === 'TENANT_ADMIN' ? '租户管理员' : row.customerAccount ? '客户' : '服务方' }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.activated ? 'success' : 'info'" size="small">
              {{ row.activated ? '已激活' : '待激活' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120" align="right">
          <template #default="{ row }">
            <el-button
              v-if="!row.activated && !row.customerAccount && !row.adminLevel"
              link
              type="primary"
              :loading="resendingId === row.id"
              :disabled="!!resendingId && resendingId !== row.id"
              @click="resend(row)"
            >
              重发激活
            </el-button>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="loadError" description="账号加载失败">
            <el-button type="primary" @click="load">重试</el-button>
          </el-empty>
          <el-empty v-else description="暂无账号" />
        </template>
      </el-table>
    </el-card>

    <el-drawer v-model="auditVisible" title="管理审计" size="min(1000px, 96vw)">
      <AuditPanel v-if="auditVisible" management="tenant" />
    </el-drawer>
    <el-dialog v-model="dialogVisible" :title="result ? '激活链接' : '开通服务方账号'" width="520px" @closed="resetDialog">
      <el-form v-if="!result" :model="form" label-width="96px" @submit.prevent="submit">
        <el-form-item label="姓名" :error="fieldErrors.name">
          <el-input v-model="form.name" maxlength="64" />
        </el-form-item>
        <el-form-item label="邮箱" :error="fieldErrors.email">
          <el-input v-model="form.email" maxlength="255" />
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
          开通
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, reactive, ref } from 'vue'
  import dayjs from 'dayjs'
  import { activationLink, copy } from '@/utils/activation'
  import { extractFieldErrors } from '@/api/error'
  import { tenantAdminApi, type AdminAccount } from '@/api/admin'

  import AuditPanel from '@/views/project/AuditPanel.vue'

  const auditVisible = ref(false)
  interface ResultView {
    tenantId: string
    lines: { label: string; value: string }[]
    activationUrl: string
    mailSent: boolean
  }

  const accounts = ref<AdminAccount[]>([])
  const loading = ref(false)
  const loadError = ref(false)
  const dialogVisible = ref(false)
  const saving = ref(false)
  const resendingId = ref<string | null>(null)
  const result = ref<ResultView | null>(null)
  const fieldErrors = ref<Record<string, string>>({})
  const form = reactive({ name: '', email: '' })

  const canSubmit = computed(() => !!form.name.trim() && !!form.email.trim())

  async function load() {
    loading.value = true
    loadError.value = false
    try {
      accounts.value = (await tenantAdminApi.listAccounts()) ?? []
    } catch {
      loadError.value = true
      accounts.value = []
    } finally {
      loading.value = false
    }
  }

  onMounted(load)

  function openCreate() {
    form.name = ''
    form.email = ''
    fieldErrors.value = {}
    result.value = null
    dialogVisible.value = true
  }

  function resetDialog() {
    form.name = ''
    form.email = ''
    fieldErrors.value = {}
    result.value = null
    saving.value = false
  }

  async function submit() {
    if (saving.value || !canSubmit.value) return
    saving.value = true
    fieldErrors.value = {}
    try {
      const created = await tenantAdminApi.createAccount({
        name: form.name.trim(),
        email: form.email.trim()
      })
      result.value = {
        tenantId: created.account.tenantId,
        lines: [
          { label: '姓名', value: created.account.name },
          { label: '邮箱', value: created.account.email }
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

  async function resend(row: AdminAccount) {
    if (resendingId.value) return
    resendingId.value = row.id
    try {
      const res = await tenantAdminApi.resendActivation(row.id)
      result.value = {
        tenantId: row.tenantId,
        lines: [
          { label: '姓名', value: row.name },
          { label: '邮箱', value: row.email }
        ],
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
