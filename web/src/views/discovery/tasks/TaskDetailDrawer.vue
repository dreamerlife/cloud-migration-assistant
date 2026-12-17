<!-- 采集任务详情抽屉（T2-10）：任务信息、失败明细与原因、重试/取消 · @spec QDS-FE v1.1.0 -->
<template>
  <el-drawer v-model="visible" :title="task?.name ?? '任务详情'" size="600px">
    <div v-loading="loading" class="detail-body">
      <template v-if="task">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="状态">
            <el-tag :type="statusTag(task.status)" size="small">{{ statusLabel(task.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="进度">{{ task.percent }}%</el-descriptions-item>
          <el-descriptions-item label="采集方式">{{ methodLabel(task.method) }}</el-descriptions-item>
          <el-descriptions-item label="采集节点">{{ nodeName(task.nodeId) }}</el-descriptions-item>
          <el-descriptions-item label="凭据">{{ task.options.credentialAlias || '—' }}</el-descriptions-item>
          <el-descriptions-item label="性能周期">{{ task.options.perfDays }} 天</el-descriptions-item>
          <el-descriptions-item label="并发">{{ task.options.concurrency }}</el-descriptions-item>
          <el-descriptions-item label="采集项">{{ itemsLabel(task.options.items) }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ formatTime(task.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ formatTime(task.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="完成时间">{{ formatTime(task.finishedAt) }}</el-descriptions-item>
          <el-descriptions-item v-if="task.retryOf" label="重试来源">
            <span :title="task.retryOf">{{ task.retryOf.slice(0, 8) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="task.options.jumpHosts.length" label="跳板机" :span="2">
            <div v-for="(jump, index) in task.options.jumpHosts" :key="index">
              {{ jump.address }} · {{ jump.credentialAlias }}
            </div>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-title">目标 ({{ task.targets.length }})</div>
        <div class="target-list">
          <el-tag v-for="target in task.targets" :key="target" size="small">{{ target }}</el-tag>
        </div>

        <template v-if="task.failures.length">
          <div class="section-title">失败主机 ({{ task.failures.length }})</div>
          <el-table :data="task.failures" size="small">
            <el-table-column prop="target" label="目标" min-width="120" />
            <el-table-column label="原因" width="140">
              <template #default="{ row }">
                <el-tag type="danger" size="small" :title="row.reason">{{ reasonLabel(row.reason) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="180" show-overflow-tooltip />
          </el-table>
        </template>
      </template>
    </div>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button
        v-if="canCancel"
        v-perm="'TASK'"
        type="warning"
        :loading="busy"
        :disabled="!session.can('TASK')"
        :title="session.can('TASK') ? '' : DENIED_TITLE"
        @click="task && emit('cancel', task)"
      >
        取消任务
      </el-button>
      <el-button
        v-if="canRetry"
        v-perm="'TASK'"
        type="primary"
        :loading="busy"
        :disabled="!session.can('TASK')"
        :title="session.can('TASK') ? '' : DENIED_TITLE"
        @click="task && emit('retry', task)"
      >
        重试失败
      </el-button>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import dayjs from 'dayjs'
  import type { NodeInfo } from '@/api/nodes'
  import {
    COLLECT_ITEM_LABEL,
    FAILURE_REASON_LABEL,
    METHOD_LABEL,
    TASK_STATUS_LABEL,
    TASK_STATUS_TAG,
    isTerminalStatus,
    type CollectTask
  } from '@/api/collectTasks'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'

  const props = defineProps<{
    modelValue: boolean
    task: CollectTask | null
    nodes: NodeInfo[]
    loading?: boolean
    busy?: boolean
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'retry', task: CollectTask): void
    (e: 'cancel', task: CollectTask): void
  }>()

  const session = useSession()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const canRetry = computed(
    () =>
      !!props.task &&
      props.task.status !== 'stopped' &&
      isTerminalStatus(props.task.status) &&
      props.task.failures.length > 0
  )
  const canCancel = computed(
    () => !!props.task && (props.task.status === 'pending' || props.task.status === 'running')
  )

  function statusLabel(status: string): string {
    return TASK_STATUS_LABEL[status] ?? status
  }

  function statusTag(status: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return TASK_STATUS_TAG[status] ?? 'info'
  }

  function methodLabel(method: string): string {
    return METHOD_LABEL[method] ?? method
  }

  function reasonLabel(reason: string): string {
    return FAILURE_REASON_LABEL[reason] ?? reason
  }

  function itemsLabel(items: string[]): string {
    if (!items.length) return '全部'
    return items.map((item) => COLLECT_ITEM_LABEL[item] ?? item).join('、')
  }

  function nodeName(nodeId: string): string {
    return props.nodes.find((node) => node.id === nodeId)?.name ?? nodeId.slice(0, 8)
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

  .target-list {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    max-height: 120px;
    overflow: auto;
  }
</style>
