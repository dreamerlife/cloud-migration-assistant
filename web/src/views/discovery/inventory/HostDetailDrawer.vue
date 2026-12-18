<!-- 主机详情抽屉（T2-11）：基础信息、来源/字段来源、中间件与数据库、进程与端口 · @spec QDS-FE v1.1.0 -->
<template>
  <el-drawer v-model="visible" :title="title" size="680px">
    <div v-loading="loading" class="detail-body">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="IP">{{ detail.host.ip || '—' }}</el-descriptions-item>
          <el-descriptions-item label="主机名">{{ detail.host.hostname || '—' }}</el-descriptions-item>
          <el-descriptions-item label="操作系统">{{ osLabel(detail.host) }}</el-descriptions-item>
          <el-descriptions-item label="规格">{{ specLabel(detail.host) }}</el-descriptions-item>
          <el-descriptions-item label="应用">{{ detail.host.appName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ formatTime(detail.host.updatedAt) }}</el-descriptions-item>
          <el-descriptions-item label="角色">
            <div class="tag-list">
              <el-tag v-for="role in detail.host.roles" :key="role" size="small">{{ roleLabel(role) }}</el-tag>
              <span v-if="!detail.host.roles.length">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="来源">
            <div class="tag-list">
              <el-tag v-for="source in detail.host.sources" :key="source" size="small" type="info">
                {{ sourceLabel(source) }}
              </el-tag>
              <span v-if="!detail.host.sources.length">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="标签" :span="2">
            <div class="tag-list">
              <el-tag v-for="tag in detail.host.flags" :key="tag" size="small" type="warning">{{ tag }}</el-tag>
              <span v-if="!detail.host.flags.length">—</span>
            </div>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-title">字段来源</div>
        <div class="tag-list">
          <el-tag v-for="(source, field) in detail.host.fieldSources" :key="field" size="small" type="info">
            {{ fieldLabel(String(field)) }} · {{ sourceLabel(source) }}
          </el-tag>
          <span v-if="!Object.keys(detail.host.fieldSources).length">—</span>
        </div>

        <template v-if="detail.middleware.length">
          <div class="section-title">中间件与数据库 ({{ detail.middleware.length }})</div>
          <el-table :data="detail.middleware" size="small">
            <el-table-column label="类型" min-width="120">
              <template #default="{ row }">{{ middlewareLabel(row.type) }}</template>
            </el-table-column>
            <el-table-column label="版本" width="130">
              <template #default="{ row }">{{ row.version || '—' }}</template>
            </el-table-column>
            <el-table-column label="端口" min-width="120">
              <template #default="{ row }">{{ middlewarePorts(row) }}</template>
            </el-table-column>
          </el-table>
        </template>

        <div class="section-title">进程 ({{ detail.processes.length }})</div>
        <el-table v-if="detail.processes.length" :data="detail.processes" size="small" max-height="240">
          <el-table-column prop="pid" label="PID" width="80" />
          <el-table-column label="用户" width="90">
            <template #default="{ row }">{{ row.user || '—' }}</template>
          </el-table-column>
          <el-table-column label="进程" min-width="120">
            <template #default="{ row }">{{ row.comm || '—' }}</template>
          </el-table-column>
          <el-table-column label="参数" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">{{ row.args || '—' }}</template>
          </el-table-column>
        </el-table>
        <span v-else class="muted">—</span>

        <div class="section-title">端口 ({{ detail.ports.length }})</div>
        <el-table v-if="detail.ports.length" :data="detail.ports" size="small" max-height="240">
          <el-table-column label="协议" width="70">
            <template #default="{ row }">{{ row.protocol || '—' }}</template>
          </el-table-column>
          <el-table-column label="地址" min-width="120">
            <template #default="{ row }">{{ row.address || '—' }}</template>
          </el-table-column>
          <el-table-column prop="port" label="端口" width="80" />
          <el-table-column label="进程" min-width="120">
            <template #default="{ row }">{{ row.process || '—' }}</template>
          </el-table-column>
          <el-table-column label="PID" width="80">
            <template #default="{ row }">{{ row.pid || '—' }}</template>
          </el-table-column>
        </el-table>
        <span v-else class="muted">—</span>
      </template>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import dayjs from 'dayjs'
  import {
    HOST_FIELD_LABEL,
    HOST_MIDDLEWARE_LABEL,
    HOST_ROLE_LABEL,
    HOST_SOURCE_LABEL,
    type HostDetail,
    type HostMiddleware,
    type HostSummary
  } from '@/api/hosts'

  const props = defineProps<{
    modelValue: boolean
    detail: HostDetail | null
    loading?: boolean
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const title = computed(() => {
    if (!props.detail) return '主机详情'
    return props.detail.host.hostname || props.detail.host.ip || '主机详情'
  })

  function sourceLabel(source: string): string {
    return HOST_SOURCE_LABEL[source] ?? source
  }

  function roleLabel(role: string): string {
    return HOST_ROLE_LABEL[role] ?? role
  }

  function middlewareLabel(type: string): string {
    return HOST_MIDDLEWARE_LABEL[type] ?? type
  }

  function fieldLabel(field: string): string {
    return HOST_FIELD_LABEL[field] ?? field
  }

  function osLabel(host: HostSummary): string {
    if (!host.osName && !host.osVersion) return '—'
    return [host.osName, host.osVersion].filter(Boolean).join(' ')
  }

  function specLabel(host: HostSummary): string {
    if (host.vcpu == null && host.memGb == null) return '—'
    return `${host.vcpu ?? '—'}C / ${host.memGb ?? '—'}GB`
  }

  function middlewarePorts(row: HostMiddleware): string {
    const ports = row.evidence?.ports
    if (Array.isArray(ports) && ports.length) return ports.join(', ')
    return '—'
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>

<style scoped lang="scss">
  .detail-body {
    min-height: 160px;
  }

  .section-title {
    margin: 16px 0 8px;
    font-size: 14px;
    font-weight: 500;
    color: var(--art-gray-900);
  }

  .tag-list {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    align-items: center;
  }

  .muted {
    color: var(--art-gray-500);
  }
</style>
