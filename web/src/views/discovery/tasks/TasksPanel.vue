<!-- 采集任务面板（T2-10）：任务列表、进度推送、新建、详情、失败重试与取消 · @spec QDS-FE v1.1.0 -->
<template>
  <div>
    <div class="flex-cb mb-3">
      <el-tag :type="stateTagType" size="small">{{ stateLabel }}</el-tag>
      <div class="flex-c gap-2">
        <el-button :loading="loading" @click="reload">刷新</el-button>
        <el-button @click="credentialsVisible = true">管理凭据</el-button>
        <el-button @click="sudoersVisible = true">sudoers 片段</el-button>
        <el-button @click="cloudSupplementsVisible = true">
          云 API 缺失项 ({{ supplements.length }})
        </el-button>
        <el-button v-perm="'TASK'" type="primary" @click="openCreate()">新建采集任务</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="tasks" row-key="id">
      <el-table-column label="任务名称" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">
          <span>{{ row.name }}</span>
          <el-tag v-if="row.retryOf" size="small" type="info" class="ml-1">重试</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="方式" width="76">
        <template #default="{ row }">{{ methodLabel(row.method) }}</template>
      </el-table-column>
      <el-table-column label="节点" min-width="110" show-overflow-tooltip>
        <template #default="{ row }">{{ nodeName(row.nodeId) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)" size="small">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="性能采样" width="112">
        <template #default="{ row }">
          <template v-if="row.sampling?.enabled">
            <el-tag
              v-if="row.sampling.status"
              :type="samplingTag(row.sampling.status)"
              size="small"
              :title="samplingCounts(row)"
            >
              {{ samplingLabel(row.sampling.status) }}
            </el-tag>
            <span v-else>—</span>
          </template>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="进度" width="130">
        <template #default="{ row }">
          <div class="progress-cell">
            <el-progress :percentage="row.percent" :stroke-width="6" :show-text="false" />
            <span class="progress-text">{{ row.percent }}%</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="目标" width="64">
        <template #default="{ row }">{{ row.targets.length }}</template>
      </el-table-column>
      <el-table-column label="失败" width="64">
        <template #default="{ row }">{{ row.failures.length }}</template>
      </el-table-column>
      <el-table-column label="操作" width="270" align="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          <el-button
            v-if="canStopSampling(row)"
            v-perm="'TASK'"
            link
            type="warning"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="stopSampling(row)"
          >
            停止采样
          </el-button>
          <el-button
            v-if="canResyncCloud(row)"
            v-perm="'TASK'"
            link
            type="primary"
            @click="openResync(row)"
          >
            再次同步
          </el-button>
          <el-button
            v-if="canRetry(row)"
            v-perm="'TASK'"
            link
            type="primary"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="retryTarget = row"
          >
            重试
          </el-button>
          <el-button
            v-if="canCancel(row)"
            v-perm="'TASK'"
            link
            type="warning"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="cancelTask(row)"
          >
            取消
          </el-button>
          <el-button
            v-if="canDelete(row)"
            link
            type="danger"
            :disabled="!session.can('TASK') || samplingActive(row) || busyTaskId === row.id"
            :title="deleteTitle(row)"
            @click="deleteTask(row)"
          >
            删除
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="暂无任务" />
      </template>
    </el-table>

    <div class="pagination">
      <el-pagination
        :current-page="page"
        :page-size="size"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        @current-change="onPageChange"
        @size-change="onSizeChange"
      />
    </div>

    <CloudResyncDialog
      v-if="resyncTarget && resyncTarget.projectId === session.projectId && session.can('TASK')"
      :task="resyncTarget"
      :node="nodes.find(node => node.id === resyncTarget?.nodeId)"
      @close="resyncTarget = null"
      @created="onResynced"
    />

    <RetryDialog v-if="retryTarget && retryTarget.projectId === session.projectId && session.can('TASK')"
      :task="retryTarget" @close="retryTarget = null" @created="onRetried" />

    <TaskFormDialog
      :key="'create-' + session.projectId"
      :agent-target="agentTarget"
      @open-task="openLinkedTask"
      v-model="taskDialogVisible"
      :project-id="session.projectId"
      :nodes="nodes"
      @created="onCreated"
      @cloud-synced="onCloudSynced"
    />

    <CloudSupplementsDialog
      v-model="cloudSupplementsVisible"
      :project-id="session.projectId"
      :refresh-key="supplementsRefreshKey"
      @host-collect="onHostCollect"
      @customer-import="onCustomerImport"
    />

    <CredentialsDrawer :key="session.projectId" v-model="credentialsVisible" :project-id="session.projectId" :nodes="nodes" />

    <SudoersDialog v-model="sudoersVisible" :project-id="session.projectId" />

    <TaskDetailDrawer
      v-model="detailVisible"
      :task="detail"
      :nodes="nodes"
      :loading="detailLoading"
      :busy="!!detail && busyTaskId === detail.id"
      @retry="retryTarget = $event"
      @resync="openResync"
      @use-agent="openCreate"
      @cancel="cancelTask"
      @stop-sampling="stopSampling"
    />
  </div>
</template>

<script setup lang="ts">
  import { computed, onBeforeUnmount, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { ElMessageBox } from 'element-plus/es/components/message-box/index'
  import { cloudSyncApi, type CloudSupplement } from '@/api/cloudSync'
  import { nodeApi, type NodeInfo } from '@/api/nodes'
  import {
    METHOD_LABEL,
    SAMPLING_STATUS_LABEL,
    SAMPLING_STATUS_TAG,
    TASK_STATUS_LABEL,
    TASK_STATUS_TAG,
    canResyncCloud,
    isTerminalStatus,
    taskApi,
    type CollectTask
  } from '@/api/collectTasks'
  import { subscribeCollectTaskStream, type StreamState } from '@/api/stream'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'
  import CloudSupplementsDialog from './CloudSupplementsDialog.vue'
  import CredentialsDrawer from './CredentialsDrawer.vue'
  import SudoersDialog from './SudoersDialog.vue'
  import TaskDetailDrawer from './TaskDetailDrawer.vue'
  import RetryDialog from './RetryDialog.vue'
  import CloudResyncDialog from './CloudResyncDialog.vue'
  import TaskFormDialog from './TaskFormDialog.vue'

  const emit = defineEmits<{
    (e: 'open-import'): void
  }>()

  const session = useSession()

  const resyncTarget = ref<CollectTask | null>(null)
  const retryTarget = ref<CollectTask | null>(null)
  const agentTarget = ref<{ nodeId: string; target: string }>()
  const taskDialogVisible = ref(false)
  const credentialsVisible = ref(false)
  const detailVisible = ref(false)
  const detail = ref<CollectTask | null>(null)
  const tasks = ref<CollectTask[]>([])
  const total = ref(0)
  const page = ref(1)
  const size = ref(20)
  const loading = ref(false)
  const nodes = ref<NodeInfo[]>([])
  const supplements = ref<CloudSupplement[]>([])
  const supplementsRefreshKey = ref(0)
  const streamState = ref<StreamState>('connecting')

  const STATE_LABEL: Record<StreamState, string> = {
    connecting: '正在连接实时推送',
    open: '实时推送已连接',
    reconnecting: '实时推送重连中',
    closed: '实时推送已断开'
  }
  const stateLabel = computed(() => STATE_LABEL[streamState.value])
  const stateTagType = computed(() =>
    streamState.value === 'open' ? 'success' : streamState.value === 'closed' ? 'danger' : 'info'
  )

  async function loadTasks() {
    const projectId = session.projectId
    if (!projectId) {
      tasks.value = []
      total.value = 0
      return
    }
    loading.value = true
    try {
      const result = await taskApi.list(projectId, { page: page.value, size: size.value })
      if (projectId !== session.projectId) return
      tasks.value = result.items ?? []
      total.value = result.total ?? 0
    } finally {
      loading.value = false
    }
  }

  async function loadNodes() {
    if (!session.projectId) {
      nodes.value = []
      return
    }
    try {
      const projectId = session.projectId
      const data = await nodeApi.list(projectId)
      if (session.projectId === projectId) nodes.value = data
    } catch {
      nodes.value = []
    }
  }

  async function loadSupplements() {
    if (!session.projectId) {
      supplements.value = []
      return
    }
    try {
      supplements.value = (await cloudSyncApi.listSupplements(session.projectId)) ?? []
    } catch {
      supplements.value = []
    }
  }

  async function reload() {
    await Promise.all([loadTasks(), loadNodes(), loadSupplements()])
  }

  // ---------- 实时推送 ----------
  let stopStream: (() => void) | null = null

  function stopSubscription() {
    stopStream?.()
    stopStream = null
  }

  function applySnapshot(snapshot: CollectTask[]) {
    const previousStatus = new Map(tasks.value.map((task) => [task.id, task.status]))
    const cloudSyncFinished = snapshot.some((task) => {
      if (task.method !== 'cloud_api' || !isTerminalStatus(task.status)) return false
      const before = previousStatus.get(task.id)
      return before !== undefined && !isTerminalStatus(before)
    })
    if (page.value === 1) {
      tasks.value = snapshot.slice(0, size.value)
      total.value = Math.max(total.value, snapshot.length)
    } else {
      const byId = new Map(snapshot.map((task) => [task.id, task]))
      tasks.value = tasks.value.map((task) => byId.get(task.id) ?? task)
    }
    if (detail.value) {
      const updated = snapshot.find((task) => task.id === detail.value?.id)
      if (updated) detail.value = updated
    }
    if (cloudSyncFinished) {
      supplementsRefreshKey.value += 1
    }
  }

  function startSubscription(projectId: string) {
    stopSubscription()
    streamState.value = 'connecting'
    stopStream = subscribeCollectTaskStream(projectId, applySnapshot, {
      onStateChange: (state) => (streamState.value = state)
    })
  }

  watch(
    () => session.projectId,
    (projectId) => {
      taskDialogVisible.value = credentialsVisible.value = detailVisible.value = false
      resyncTarget.value = retryTarget.value = detail.value = null
      agentTarget.value = undefined
      tasks.value = []
      nodes.value = []
      if (!projectId) {
        stopSubscription()
        total.value = 0
        supplements.value = []
        return
      }
      page.value = 1
      void reload()
      startSubscription(projectId)
    },
    { immediate: true }
  )

  onBeforeUnmount(stopSubscription)

  // ---------- 分页 ----------
  function onPageChange(value: number) {
    page.value = value
    void loadTasks()
  }

  function onSizeChange(value: number) {
    size.value = value
    page.value = 1
    void loadTasks()
  }

  // ---------- 新建任务与扩展方式 ----------
  const cloudSupplementsVisible = ref(false)
  const sudoersVisible = ref(false)

  function onCreated() {
    page.value = 1
    void loadTasks()
    void loadSupplements()
  }

  function openResync(task: CollectTask) {
    if (!canResyncCloud(task) || !session.can('TASK') || task.projectId !== session.projectId) return
    detailVisible.value = false
    resyncTarget.value = task
    void loadNodes()
  }

  function onResynced() {
    resyncTarget.value = null
    onCreated()
  }

  function onCloudSynced() {
    page.value = 1
    void loadTasks()
    void loadSupplements()
    cloudSupplementsVisible.value = true
  }

  function onHostCollect() {
    cloudSupplementsVisible.value = false
    openCreate()
  }

  function openCreate(target?: { nodeId: string; target: string }) {
    if (!session.can('TASK')) return
    detailVisible.value = false
    agentTarget.value = target
    taskDialogVisible.value = true
  }

  async function openLinkedTask(id: string) {
    const projectId = session.projectId
    try {
      const task = await taskApi.detail(projectId, id)
      if (session.projectId !== projectId || !taskDialogVisible.value) return
      taskDialogVisible.value = false
      detail.value = task
      detailVisible.value = true
    } catch {
      // 统一请求层显示错误，保留下发结果。
    }
  }

  function onCustomerImport() {
    cloudSupplementsVisible.value = false
    emit('open-import')
  }

  // ---------- 详情与操作 ----------
  const detailLoading = ref(false)
  const busyTaskId = ref('')

  async function openDetail(row: CollectTask) {
    detail.value = row
    detailVisible.value = true
    if (!session.projectId) return
    detailLoading.value = true
    try {
      const data = await taskApi.detail(session.projectId, row.id)
      if (session.projectId === row.projectId && detail.value?.id === row.id) detail.value = data
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      detailLoading.value = false
    }
  }

  function canRetry(task: CollectTask): boolean {
    return task.status !== 'stopped' && isTerminalStatus(task.status) && task.failures.length > 0
  }

  function canCancel(task: CollectTask): boolean {
    return task.status === 'pending' || task.status === 'running'
  }

  function canDelete(task: CollectTask): boolean {
    return isTerminalStatus(task.status)
  }

  function samplingActive(task: CollectTask): boolean {
    const sampling = task.sampling
    return !!sampling?.enabled && sampling.pending + sampling.running + sampling.degraded + sampling.stopping > 0
  }

  function deleteTitle(task: CollectTask): string {
    if (!session.can('TASK')) return DENIED_TITLE
    return samplingActive(task) ? '请先停止性能采样' : ''
  }

  function canStopSampling(task: CollectTask): boolean {
    const sampling = task.sampling
    return !!sampling?.enabled && sampling.pending + sampling.running + sampling.degraded > 0
  }

  function samplingLabel(status: string): string {
    return SAMPLING_STATUS_LABEL[status] ?? '未知状态'
  }

  function samplingTag(status: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return SAMPLING_STATUS_TAG[status] ?? 'info'
  }

  function samplingCounts(task: CollectTask): string {
    const sampling = task.sampling
    if (!sampling) return ''
    return `运行 ${sampling.running} · 异常 ${sampling.degraded} · 到期 ${sampling.completed} · 停止 ${sampling.stopped} · 失败 ${sampling.failed} · 跳过 ${sampling.skipped}`
  }

  async function stopSampling(task: CollectTask) {
    if (!session.projectId || !session.can('TASK') || busyTaskId.value) return
    const confirmed = await ElMessageBox.confirm(`确认停止任务 ${task.name} 的性能采样？`, '停止采样', {
      type: 'warning'
    })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    busyTaskId.value = task.id
    try {
      const updated = await taskApi.stopSampling(session.projectId, task.id)
      ElMessage.success('已提交停止采样')
      if (detail.value?.id === task.id) detail.value = updated
      await loadTasks()
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      busyTaskId.value = ''
    }
  }

  function onRetried() {
    retryTarget.value = null
    detailVisible.value = false
    page.value = 1
    void loadTasks()
  }

  async function cancelTask(task: CollectTask) {
    if (!session.projectId || !session.can('TASK') || busyTaskId.value) return
    const confirmed = await ElMessageBox.confirm(`确认取消任务 ${task.name}？`, '取消任务', { type: 'warning' })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    busyTaskId.value = task.id
    try {
      const cancelled = await taskApi.cancel(session.projectId, task.id)
      ElMessage.success('任务已取消')
      if (detail.value?.id === task.id) detail.value = cancelled
      await loadTasks()
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      busyTaskId.value = ''
    }
  }

  async function deleteTask(task: CollectTask) {
    if (!session.projectId || !session.can('TASK') || busyTaskId.value) return
    const confirmed = await ElMessageBox.confirm(
      `确认删除任务 ${task.name}？任务记录与失败明细将被永久删除。`,
      '删除任务',
      { type: 'warning' }
    )
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    busyTaskId.value = task.id
    try {
      await taskApi.remove(session.projectId, task.id)
      ElMessage.success('任务已删除')
      if (detail.value?.id === task.id) {
        detailVisible.value = false
        detail.value = null
      }
      if (tasks.value.length === 1 && page.value > 1) page.value -= 1
      await loadTasks()
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      busyTaskId.value = ''
    }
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

  function nodeName(nodeId: string): string {
    return nodes.value.find((node) => node.id === nodeId)?.name ?? '—'
  }
</script>

<style scoped lang="scss">
  .progress-cell {
    display: flex;
    gap: 8px;
    align-items: center;

    .el-progress {
      flex: 1;
    }
  }

  .progress-text {
    width: 36px;
    font-size: 12px;
    color: var(--art-gray-600);
    text-align: right;
  }

  .pagination {
    display: flex;
    justify-content: flex-end;
    margin-top: 12px;
  }
</style>
