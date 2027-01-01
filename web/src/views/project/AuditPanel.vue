<template>
  <div class="filters">
    <el-select v-model="action" filterable clearable placeholder="操作类型" style="width: 200px">
      <el-option v-for="(label, code) in labels" :key="code" :label="label" :value="code" />
    </el-select>
    <el-date-picker v-model="dates" type="daterange" start-placeholder="开始日期" end-placeholder="结束日期" />
    <el-button type="primary" :loading="loading" @click="load(1)">查询</el-button>
    <el-button v-if="projectId" :loading="exporting" :disabled="loading || !total" @click="download">导出 CSV</el-button>
  </div>
  <el-table v-loading="loading" :data="entries" row-key="id" max-height="480">
    <el-table-column label="时间" width="178">
      <template #default="{ row }">{{ dayjs(row.createdAt).format('YYYY-MM-DD HH:mm:ss') }}</template>
    </el-table-column>
    <el-table-column label="操作人" min-width="140" show-overflow-tooltip>
      <template #default="{ row }">{{ row.actorLabel || '—' }}</template>
    </el-table-column>
    <el-table-column label="操作" min-width="120" show-overflow-tooltip>
      <template #default="{ row }">{{ row.actionLabel || labels[row.action] || '其他操作' }}</template>
    </el-table-column>
    <el-table-column label="对象" min-width="180" show-overflow-tooltip>
      <template #default="{ row }">
        <span :title="row.action === 'CLOUD_SYNC_RECONCILE' ? row.target : undefined">{{ row.targetLabel || '—' }}</span>
      </template>
    </el-table-column>
    <el-table-column label="详情" min-width="240" show-overflow-tooltip>
      <template #default="{ row }">
        <span :title="row.action === 'CLOUD_SYNC' ? row.detail?.regions : undefined">{{ row.detailSummary || '—' }}</span>
      </template>
    </el-table-column>
    <template #empty>
      <el-empty :description="failed ? '审计日志加载失败' : '暂无审计日志'" :image-size="64">
        <el-button v-if="failed" @click="load(page)">重试</el-button>
      </el-empty>
    </template>
  </el-table>
  <el-pagination v-if="total" class="mt-3" :current-page="page" :total="total" :page-size="size"
    layout="total, prev, pager, next" @current-change="load" />
</template>

<script setup lang="ts">
  import { computed, onBeforeUnmount, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import { auditApi, type AuditEntry, type AuditFilters } from '@/api/audit'
  import { saveBlob } from '@/utils/download'

  const props = defineProps<{ projectId?: string; management?: 'platform' | 'tenant' }>()
  const labels: Record<string, string> = props.management ? {
    TENANT_CREATE: '创建租户', TENANT_ADMIN_ASSIGN: '设置租户管理员', ACCOUNT_CREATE: '开通账号',
    ACTIVATION_RESEND: '重发激活', ACCOUNT_ACTIVATED: '账号激活', PLATFORM_ADMIN_BOOTSTRAP: '平台管理员初始化'
  } : {
    LOGIN_SUCCESS: '登录成功', LOGIN_FAILED: '登录失败', INVITATION_ACCEPTED: '接受邀请',
    PROJECT_CREATE: '创建项目', PROJECT_UPDATE: '修改项目', PROJECT_ARCHIVE: '归档项目', PROJECT_UNARCHIVE: '恢复项目',
    MEMBER_INVITE: '邀请成员', MEMBER_ROLE_CHANGE: '变更角色', MEMBER_REMOVE: '移除成员', CREDENTIAL_USE: '使用凭据',
    AGENT_INSTALL_TOKEN: '生成安装令牌', AGENT_DEPLOY: '部署 Agent', AGENT_CONTROL: '控制 Agent',
    CLOUD_SYNC: '云资源同步', CLOUD_SYNC_RECONCILE: '同步清理', COLLECT_TASK_RETRY: '重试采集',
    COLLECT_TASK_DELETE: '删除采集任务', INVENTORY_IMPORT: '导入比对', INVENTORY_IMPORT_APPLY: '合并清单',
    COLLECT_COMMAND: '执行采集命令', SAMPLING_START: '启动采样', SAMPLING_RENEW: '续期采样',
    SAMPLING_STOP: '停止采样', SAMPLING_FAILED: '采样失败', SAMPLING_TAKEOVER: '接管采样',
    ADJUST: '调整', FREEZE: '定版', EXPORT: '导出', MODEL_CALL: '模型调用'
  }
  const action = ref('')
  const dates = ref<[Date, Date] | null>(null)
  const filters = computed<AuditFilters>(() => ({
    action: action.value || undefined,
    from: dates.value?.[0]?.toISOString(),
    to: dates.value?.[1] ? dayjs(dates.value[1]).add(1, 'day').startOf('day').toISOString() : undefined
  }))
  const entries = ref<AuditEntry[]>([])
  const size = 20
  const page = ref(1)
  const total = ref(0)
  const loading = ref(false)
  const failed = ref(false)
  const exporting = ref(false)
  let request = 0
  let active = true
  onBeforeUnmount(() => { active = false })

  async function load(next: number) {
    const id = ++request
    page.value = next
    loading.value = true
    failed.value = false
    try {
      const params = { ...filters.value, page: next, size }
      const data = props.management === 'platform' ? await auditApi.platform(params)
        : props.management === 'tenant' ? await auditApi.tenant(params)
        : await auditApi.list(props.projectId!, params)
      if (id !== request) return
      entries.value = data.items ?? []
      total.value = data.total ?? 0
    } catch {
      if (id !== request) return
      failed.value = true
      entries.value = []
      total.value = 0
    } finally {
      if (id === request) loading.value = false
    }
  }
  watch(filters, () => void load(1), { immediate: true })

  async function download() {
    if (!props.projectId) return
    exporting.value = true
    try {
      const blob = await auditApi.exportCsv(props.projectId, filters.value)
      if (active) saveBlob(blob, 'audit-logs.csv')
    } catch {
      // 统一请求层显示导出错误。
    } finally {
      exporting.value = false
    }
  }
</script>

<style scoped>
  .filters { display: flex; gap: 12px; flex-wrap: wrap; margin-bottom: 16px; }
  .filters :deep(.el-date-editor) { flex-grow: 0; }
</style>
