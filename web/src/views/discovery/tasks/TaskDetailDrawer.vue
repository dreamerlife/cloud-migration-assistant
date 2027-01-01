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
          <el-descriptions-item label="性能周期">
            {{ task.method === 'cloud_api' || task.options.samplingEnabled ? `${task.options.perfDays} 天` : '—' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="task.sampling?.enabled" label="采样状态">
            <el-tag v-if="task.sampling.status" :type="samplingTag(task.sampling.status)" size="small">
              {{ samplingLabel(task.sampling.status) }}
            </el-tag>
            <span v-else>—</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="task.sampling?.enabled" label="采样周期">
            {{ formatTime(task.sampling.startedAt) }} ~ {{ formatTime(task.sampling.expiresAt) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="task.sampling?.enabled" label="采样主机">
            {{ samplingSummary(task) }}
          </el-descriptions-item>
          <el-descriptions-item label="并发">{{ task.options.concurrency }}</el-descriptions-item>
          <el-descriptions-item label="采集项">{{ itemsLabel(task.options.items) }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ formatTime(task.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ formatTime(task.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="完成时间">{{ formatTime(task.finishedAt) }}</el-descriptions-item>
          <el-descriptions-item v-if="task.retryOf" label="重试来源">
            <span>{{ retrySource || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="task.options.jumpHosts.length" label="跳板机" :span="2">
            <div v-for="(jump, index) in task.options.jumpHosts" :key="index">
              {{ jump.address }} · {{ jump.credentialAlias }}
            </div>
          </el-descriptions-item>
        </el-descriptions>

        <div class="section-title">目标 ({{ task.targets.length }})</div>
        <div class="target-list">
          <el-tag v-for="target in task.targets" :key="target" size="small" :title="target">
            {{ task.method === 'cloud_api' ? cloudTargetLabel(target) : target }}
          </el-tag>
        </div>

        <template v-if="task.failures.length">
          <div class="section-title">{{ task.method === 'cloud_api' ? '同步失败地域' : '配置失败主机' }} ({{ task.failures.length }})</div>
          <el-table :data="task.failures" size="small">
            <el-table-column label="目标" min-width="120">
              <template #default="{ row }">
                <span :title="row.target">{{ task?.method === 'cloud_api' ? cloudTargetLabel(row.target) : row.target }}</span>
              </template>
            </el-table-column>
            <el-table-column label="原因" width="140">
              <template #default="{ row }">
                <el-tag type="danger" size="small" :title="reasonLabel(row.reason)">{{ reasonLabel(row.reason) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="110" show-overflow-tooltip />
            <el-table-column v-if="winrmFallback" label="操作" width="108">
              <template #default="{ row }">
                <el-button v-if="row.reason === 'winrm_disabled'" link type="primary"
                  @click="task && emit('use-agent', { nodeId: task.nodeId, target: row.target })">改用 Agent</el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>

        <template v-if="task.sampling?.enabled">
          <div class="section-title">性能采样主机 ({{ samplingTotal }})</div>
          <el-table v-loading="samplingLoading" :data="samplingJobs" size="small">
            <el-table-column prop="target" label="目标" min-width="120" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="samplingTag(row.status)" size="small">{{ samplingLabel(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="最近成功" width="150">
              <template #default="{ row }">{{ formatTime(row.lastSampledAt) }}</template>
            </el-table-column>
            <el-table-column label="原因" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                {{ samplingReason(row.failureReason || row.stopReason) }}
              </template>
            </el-table-column>
          </el-table>
          <div v-if="samplingTotal > samplingSize" class="pagination">
            <el-pagination
              :current-page="samplingPage"
              :page-size="samplingSize"
              :total="samplingTotal"
              layout="prev, pager, next"
              @current-change="onSamplingPageChange"
            />
          </div>
          <template v-if="samplingSkips.length">
            <div class="section-title">跳过主机 ({{ samplingSkips.length }})</div>
            <div class="target-list">
              <el-tag v-for="skip in samplingSkips" :key="`${skip.target}-${skip.reason}`" size="small" type="info">
                {{ skip.target }} · {{ samplingReason(skip.reason) }}
              </el-tag>
            </div>
          </template>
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
        v-if="canStopSampling"
        v-perm="'TASK'"
        type="warning"
        :loading="busy"
        :disabled="!session.can('TASK')"
        :title="session.can('TASK') ? '' : DENIED_TITLE"
        @click="task && emit('stop-sampling', task)"
      >
        停止采样
      </el-button>
      <el-button
        v-if="task && canResyncCloud(task)"
        v-perm="'TASK'"
        type="primary"
        @click="emit('resync', task)"
      >
        再次同步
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
  import { computed, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import { cloudTargetLabel } from '@/api/cloudSync'
  import type { NodeInfo } from '@/api/nodes'
  import {
    COLLECT_ITEM_LABEL,
    FAILURE_REASON_LABEL,
    METHOD_LABEL,
    SAMPLING_REASON_LABEL,
    SAMPLING_STATUS_LABEL,
    SAMPLING_STATUS_TAG,
    TASK_STATUS_LABEL,
    TASK_STATUS_TAG,
    canResyncCloud,
    isTerminalStatus,
    taskApi,
    type CollectTask,
    type SamplingJob,
    type SamplingSkip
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
    (e: 'resync', task: CollectTask): void
    (e: 'use-agent', target: { nodeId: string; target: string }): void
    (e: 'cancel', task: CollectTask): void
    (e: 'stop-sampling', task: CollectTask): void
  }>()

  const session = useSession()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const winrmFallback = computed(() => session.can('TASK') && props.task?.method === 'winrm' &&
    props.task.failures.some(item => item.reason === 'winrm_disabled'))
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
  const canStopSampling = computed(() => {
    const sampling = props.task?.sampling
    return !!sampling?.enabled && sampling.pending + sampling.running + sampling.degraded > 0
  })

  const samplingJobs = ref<SamplingJob[]>([])
  const samplingSkips = ref<SamplingSkip[]>([])
  const samplingTotal = ref(0)
  const samplingPage = ref(1)
  const samplingSize = 10
  const samplingLoading = ref(false)
  const retrySource = ref('')
  let retryRequest = 0

  async function loadRetrySource() {
    const id = ++retryRequest
    const task = props.task
    retrySource.value = ''
    if (!task?.retryOf || !task.projectId) return
    try {
      const source = await taskApi.detail(task.projectId, task.retryOf)
      if (id === retryRequest) retrySource.value = source.name || '—'
    } catch {
      if (id === retryRequest) retrySource.value = '原任务已删除'
    }
  }

  async function loadSampling() {
    const task = props.task
    if (!task || !task.sampling?.enabled || !task.projectId) {
      samplingJobs.value = []
      samplingSkips.value = []
      samplingTotal.value = 0
      return
    }
    samplingLoading.value = true
    try {
      const detail = await taskApi.sampling(task.projectId, task.id, {
        page: samplingPage.value,
        size: samplingSize
      })
      samplingJobs.value = detail.jobs.items ?? []
      samplingTotal.value = detail.jobs.total ?? 0
      samplingSkips.value = detail.skips ?? []
    } catch {
      samplingJobs.value = []
      samplingSkips.value = []
      samplingTotal.value = 0
    } finally {
      samplingLoading.value = false
    }
  }

  function onSamplingPageChange(page: number) {
    samplingPage.value = page
    void loadSampling()
  }

  watch(
    () => [props.modelValue, props.task?.id, props.task?.sampling?.status, props.task?.updatedAt],
    ([open]) => {
      if (!open) return
      samplingPage.value = 1
      void loadSampling()
      void loadRetrySource()
    },
    { immediate: true }
  )

  function samplingLabel(status: string): string {
    return SAMPLING_STATUS_LABEL[status] ?? '未知状态'
  }

  function samplingTag(status: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return SAMPLING_STATUS_TAG[status] ?? 'info'
  }

  function samplingReason(reason: string | null): string {
    if (!reason) return '—'
    return SAMPLING_REASON_LABEL[reason] ?? '其他原因'
  }

  function samplingSummary(task: CollectTask): string {
    const s = task.sampling
    if (!s) return '—'
    return `运行 ${s.running} · 异常 ${s.degraded} · 到期 ${s.completed} · 停止 ${s.stopped} · 失败 ${s.failed} · 跳过 ${s.skipped}`
  }

  function statusLabel(status: string): string {
    return TASK_STATUS_LABEL[status] ?? '未知状态'
  }

  function statusTag(status: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return TASK_STATUS_TAG[status] ?? 'info'
  }

  function methodLabel(method: string): string {
    return METHOD_LABEL[method] ?? '其他'
  }

  function reasonLabel(reason: string): string {
    return FAILURE_REASON_LABEL[reason] ?? '其他原因'
  }

  function itemsLabel(items: string[]): string {
    if (!items.length) return '全部'
    return items.map((item) => COLLECT_ITEM_LABEL[item] ?? '其他').join('、')
  }

  function nodeName(nodeId: string): string {
    return props.nodes.find((node) => node.id === nodeId)?.name ?? '—'
  }

  function formatTime(value: string | null | undefined): string {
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

  .pagination {
    display: flex;
    justify-content: flex-end;
    margin-top: 8px;
  }
</style>
