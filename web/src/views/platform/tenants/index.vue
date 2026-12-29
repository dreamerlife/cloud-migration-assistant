<!-- 租户管理（平台管理员）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">租户管理</h3>
        <el-button type="primary" @click="openCreate">创建租户</el-button>
      </div>

      <el-table v-loading="loading" :data="tenants" row-key="id">
        <el-table-column prop="name" label="租户名称" min-width="180" show-overflow-tooltip />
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

    <el-dialog v-model="dialogVisible" :title="result ? '激活链接' : '创建租户'" width="520px" @closed="resetDialog">
      <el-form v-if="!result" :model="form" label-width="96px" @submit.prevent="submit">
        <el-form-item label="租户名称" :error="fieldErrors.name">
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="管理员姓名" :error="fieldErrors.adminName">
          <el-input v-model="form.adminName" maxlength="64" />
        </el-form-item>
        <el-form-item label="管理员邮箱" :error="fieldErrors.adminEmail">
          <el-input v-model="form.adminEmail" maxlength="255" />
        </el-form-item>
      </el-form>
      <el-form v-else label-width="96px">
        <el-form-item v-for="line in result.lines" :key="line.label" :label="line.label">
          {{ line.value }}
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
          创建
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, reactive, ref } from 'vue'
  import dayjs from 'dayjs'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { extractFieldErrors } from '@/api/error'
  import { platformAdminApi, type PlatformTenant } from '@/api/admin'

  interface ResultView {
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
  const form = reactive({ name: '', adminName: '', adminEmail: '' })

  const canSubmit = computed(
    () => !!form.name.trim() && !!form.adminName.trim() && !!form.adminEmail.trim()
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
    form.name = ''
    form.adminName = ''
    form.adminEmail = ''
    fieldErrors.value = {}
    result.value = null
    dialogVisible.value = true
  }

  function resetDialog() {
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
      const created = await platformAdminApi.createTenant({
        name: form.name.trim(),
        adminName: form.adminName.trim(),
        adminEmail: form.adminEmail.trim()
      })
      result.value = {
        lines: [
          { label: '租户名称', value: created.tenantName },
          { label: '管理员邮箱', value: created.admin.email }
        ],
        activationUrl: created.activationUrl,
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
        lines: [{ label: '管理员邮箱', value: row.adminEmail || '—' }],
        activationUrl: res.activationUrl,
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

  async function copy(text: string) {
    try {
      await navigator.clipboard?.writeText(text)
      ElMessage.success('已复制')
    } catch {
      ElMessage.error('复制失败')
    }
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>
