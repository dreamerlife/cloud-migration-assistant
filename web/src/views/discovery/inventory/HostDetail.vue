<!-- 资源详情页：顶部概览卡与多页签（概览信息 / 中间件与数据库 / 进程列表 / 监听端口） · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height detail-page">
    <el-card v-loading="loading" shadow="never" class="overview-card">
      <div class="flex-cb">
        <div class="overview-main">
          <div class="overview-title-row">
            <el-button link @click="goBack" aria-label="返回资源清单">
              <el-icon><IconArrowLeft /></el-icon>
            </el-button>
            <h3 class="m-0 text-lg font-600">{{ pageTitle }}</h3>
            <el-tag v-for="role in detail?.host.roles ?? []" :key="role" size="small">
              {{ roleLabel(role) }}
            </el-tag>
            <el-tag v-for="source in detail?.host.sources ?? []" :key="source" size="small" type="info">
              {{ sourceLabel(source) }}
            </el-tag>
            <el-tag v-for="tag in detail?.host.flags ?? []" :key="tag" size="small" :type="hostFlagTagType(tag)">
              {{ tag }}
            </el-tag>
          </div>
          <div v-if="detail" class="overview-meta">
            <span>{{ detail.host.ip || '—' }}</span>
            <span class="meta-sep">·</span>
            <span>{{ osLabel(detail.host) }}</span>
            <span class="meta-sep">·</span>
            <span>{{ specLabel(detail.host) }}</span>
            <span class="meta-sep">·</span>
            <span>{{ detail.host.appName || '—' }}</span>
          </div>
        </div>
        <div class="flex-c gap-2">
          <span v-if="detail" class="updated-time">{{ formatTime(detail.host.updatedAt) }}</span>
          <el-tooltip
            v-if="detail && session.can('TASK') && agentControlDisabledReason(detail.host)"
            :content="agentControlDisabledReason(detail.host)"
            placement="top"
          >
            <span><el-button disabled>Agent 控制</el-button></span>
          </el-tooltip>
          <el-button
            v-else-if="detail && session.can('TASK') && hostAgentState(detail.host) !== 'none'"
            :disabled="!detail.host.ip"
            @click="controlVisible = true"
          >Agent 控制</el-button>
          <el-button :loading="loading" @click="loadDetail">刷新</el-button>
        </div>
      </div>
    </el-card>

    <AgentControlDialog
      v-if="controlVisible && detail && detail.host.projectId === session.projectId && detail.host.id === hostId && session.can('TASK')"
      :host="detail.host" @close="controlVisible = false" />
    <el-card shadow="never" class="art-table-card tabs-card">
      <template v-if="loadError">
        <el-empty description="加载失败">
          <el-button type="primary" @click="loadDetail">重试</el-button>
        </el-empty>
      </template>
      <el-tabs v-else-if="detail" v-model="activeTab">
        <el-tab-pane label="概览信息" name="overview">
          <el-descriptions :column="3" border>
            <el-descriptions-item label="主机名">{{ detail.host.hostname || '—' }}</el-descriptions-item>
            <el-descriptions-item label="IP">{{ detail.host.ip || '—' }}</el-descriptions-item>
            <el-descriptions-item label="公网 IP">
              {{ detail.host.publicIps?.length ? detail.host.publicIps.join('、') : '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="操作系统">{{ osLabel(detail.host) }}</el-descriptions-item>
            <el-descriptions-item label="规格">{{ specLabel(detail.host) }}</el-descriptions-item>
            <el-descriptions-item label="应用">{{ detail.host.appName || '—' }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{ formatTime(detail.host.updatedAt) }}</el-descriptions-item>
            <el-descriptions-item label="运行状态">
              <HostStatusTag :host="detail.host" kind="power" />
            </el-descriptions-item>
            <el-descriptions-item label="Agent 状态">
              <HostStatusTag :host="detail.host" kind="agent" />
            </el-descriptions-item>
            <el-descriptions-item label="云端采集时间">{{ formatTime(detail.host.powerStatusAt ?? null) }}</el-descriptions-item>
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
            <el-descriptions-item label="标签">
              <div class="tag-list">
                <el-tag v-for="tag in detail.host.flags" :key="tag" size="small" :type="hostFlagTagType(tag)">{{ tag }}</el-tag>
                <span v-if="!detail.host.flags.length">—</span>
              </div>
            </el-descriptions-item>
          </el-descriptions>

          <div class="section-title">字段来源</div>
          <el-table v-if="fieldSourceRows.length" :data="fieldSourceRows" border size="small">
            <el-table-column prop="label" label="字段" width="200" />
            <el-table-column label="来源">
              <template #default="{ row }">
                <el-tag size="small" type="info">{{ row.sourceLabel }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无数据" :image-size="64" />
        </el-tab-pane>

        <el-tab-pane label="性能曲线" name="performance" lazy>
          <el-descriptions v-if="detail.sampling" :column="4" border size="small" class="sampling-info">
            <el-descriptions-item label="采样来源">{{ sourceLabel(detail.sampling.method) }}</el-descriptions-item>
            <el-descriptions-item label="采样状态">
              <el-tag :type="samplingTag(detail.sampling.status)" size="small">
                {{ samplingLabel(detail.sampling.status) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="最近成功">
              {{ formatTime(detail.sampling.lastSampledAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="采样截止">
              {{ formatTime(detail.sampling.expiresAt) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.sampling.failureCount" label="失败次数">
              {{ detail.sampling.failureCount }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.sampling.failureReason" label="失败原因">
              {{ samplingReason(detail.sampling.failureReason) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.sampling.stopReason" label="停止原因">
              {{ samplingReason(detail.sampling.stopReason) }}
            </el-descriptions-item>
          </el-descriptions>
          <HostMetricsPanel :project-id="session.projectId" :host-id="hostId" />
        </el-tab-pane>

        <el-tab-pane :label="`中间件与数据库 (${detail.middleware.length})`" name="middleware">
          <el-table v-if="detail.middleware.length" :data="detail.middleware" border>
            <el-table-column label="类型" min-width="160">
              <template #default="{ row }">{{ middlewareLabel(row.type) }}</template>
            </el-table-column>
            <el-table-column label="版本" width="160">
              <template #default="{ row }">{{ row.version || '—' }}</template>
            </el-table-column>
            <el-table-column label="端口" min-width="160">
              <template #default="{ row }">{{ middlewarePorts(row) }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无数据" />
        </el-tab-pane>

        <el-tab-pane :label="`进程列表 (${detail.processes.length})`" name="processes">
          <div class="tab-toolbar">
            <el-input
              v-model="processKeyword"
              class="tab-search"
              placeholder="进程名 / 参数 / 用户"
              clearable
            />
          </div>
          <el-table v-if="filteredProcesses.length" :data="filteredProcesses" border>
            <el-table-column prop="pid" label="PID" width="96" />
            <el-table-column label="用户" width="120">
              <template #default="{ row }">{{ row.user || '—' }}</template>
            </el-table-column>
            <el-table-column label="进程" min-width="160">
              <template #default="{ row }">{{ row.comm || '—' }}</template>
            </el-table-column>
            <el-table-column label="参数" min-width="320" show-overflow-tooltip>
              <template #default="{ row }">{{ row.args || '—' }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无数据" />
        </el-tab-pane>

        <el-tab-pane :label="`监听端口 (${detail.ports.length})`" name="ports">
          <div class="tab-toolbar">
            <el-select v-model="portProtocol" class="tab-select" placeholder="协议" clearable>
              <el-option v-for="proto in protocolOptions" :key="proto" :label="proto" :value="proto" />
            </el-select>
            <el-input
              v-model="portKeyword"
              class="tab-search"
              placeholder="地址 / 端口 / 进程"
              clearable
            />
          </div>
          <el-table v-if="filteredPorts.length" :data="filteredPorts" border>
            <el-table-column label="协议" width="90">
              <template #default="{ row }">{{ row.protocol || '—' }}</template>
            </el-table-column>
            <el-table-column label="地址" min-width="160">
              <template #default="{ row }">{{ row.address || '—' }}</template>
            </el-table-column>
            <el-table-column prop="port" label="端口" width="100" />
            <el-table-column label="进程" min-width="160">
              <template #default="{ row }">{{ row.process || '—' }}</template>
            </el-table-column>
            <el-table-column label="PID" width="96">
              <template #default="{ row }">{{ row.pid || '—' }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无数据" />
        </el-tab-pane>

        <el-tab-pane :label="`磁盘与分区 (${detail.disks.length + detail.partitions.length})`" name="storage">
          <template v-if="detail.disks.length || detail.partitions.length">
            <div class="section-title">磁盘 ({{ detail.disks.length }})</div>
            <el-table v-if="detail.disks.length" :data="detail.disks" border>
              <el-table-column label="名称" min-width="140">
                <template #default="{ row }">{{ row.name || '—' }}</template>
              </el-table-column>
              <el-table-column label="类型" width="100">
                <template #default="{ row }">{{ row.type || '—' }}</template>
              </el-table-column>
              <el-table-column label="型号" min-width="180">
                <template #default="{ row }">{{ row.model || '—' }}</template>
              </el-table-column>
              <el-table-column label="容量" width="120">
                <template #default="{ row }">{{ formatBytes(row.sizeBytes) }}</template>
              </el-table-column>
              <el-table-column label="介质" width="100">
                <template #default="{ row }">{{ rotationalLabel(row.rotational) }}</template>
              </el-table-column>
              <el-table-column label="挂载点" min-width="160">
                <template #default="{ row }">{{ row.mountpoint || '—' }}</template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="暂无数据" :image-size="64" />

            <div class="section-title">分区 ({{ detail.partitions.length }})</div>
            <el-table v-if="detail.partitions.length" :data="detail.partitions" border>
              <el-table-column label="设备" min-width="180">
                <template #default="{ row }">{{ row.device || '—' }}</template>
              </el-table-column>
              <el-table-column label="挂载点" min-width="140">
                <template #default="{ row }">{{ row.mountpoint || '—' }}</template>
              </el-table-column>
              <el-table-column label="文件系统" width="110">
                <template #default="{ row }">{{ row.fstype || '—' }}</template>
              </el-table-column>
              <el-table-column label="容量" width="120">
                <template #default="{ row }">{{ formatBytes(row.sizeBytes) }}</template>
              </el-table-column>
              <el-table-column label="已用" width="120">
                <template #default="{ row }">{{ formatBytes(row.usedBytes) }}</template>
              </el-table-column>
              <el-table-column label="可用" width="120">
                <template #default="{ row }">{{ formatBytes(row.availableBytes) }}</template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="暂无数据" :image-size="64" />
          </template>
          <el-empty v-else description="暂无数据" />
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import dayjs from 'dayjs'
  import IconArrowLeft from '~icons/ri/arrow-left-line'
  import {
    HOST_FIELD_LABEL,
    HOST_MIDDLEWARE_LABEL,
    HOST_ROLE_LABEL,
    HOST_SOURCE_LABEL,
    agentControlDisabledReason,
    hostAgentState,
    hostApi,
    hostFlagTagType,
    type HostDetail,
    type HostMiddleware,
    type HostSummary
  } from '@/api/hosts'
  import { SAMPLING_REASON_LABEL, SAMPLING_STATUS_LABEL, SAMPLING_STATUS_TAG } from '@/api/collectTasks'
  import { useSession } from '@/stores/session'
  import AgentControlDialog from './AgentControlDialog.vue'
  import HostStatusTag from './HostStatusTag.vue'
  import HostMetricsPanel from './HostMetricsPanel.vue'

  const route = useRoute()
  const router = useRouter()
  const session = useSession()

  const controlVisible = ref(false)
  const activeTab = ref('overview')
  const loading = ref(false)
  const loadError = ref(false)
  const detail = ref<HostDetail | null>(null)
  const processKeyword = ref('')
  const portProtocol = ref('')
  const portKeyword = ref('')

  const hostId = computed(() => String(route.params.id ?? ''))
  const pageTitle = computed(() => {
    if (!detail.value) return '资源详情'
    return detail.value.host.hostname || detail.value.host.ip || '资源详情'
  })

  const fieldSourceRows = computed(() => {
    const sources = detail.value?.host.fieldSources ?? {}
    return Object.entries(sources).map(([field, source]) => ({
      field,
      label: fieldLabel(field),
      source,
      sourceLabel: sourceLabel(source)
    }))
  })

  const filteredProcesses = computed(() => {
    const list = detail.value?.processes ?? []
    const kw = processKeyword.value.trim().toLowerCase()
    if (!kw) return list
    return list.filter((item) =>
      [item.comm, item.args, item.user, String(item.pid ?? '')]
        .filter(Boolean)
        .some((text) => text!.toLowerCase().includes(kw))
    )
  })

  const protocolOptions = computed(() => {
    const set = new Set<string>()
    for (const item of detail.value?.ports ?? []) {
      if (item.protocol) set.add(item.protocol)
    }
    return Array.from(set)
  })

  const filteredPorts = computed(() => {
    const list = detail.value?.ports ?? []
    const kw = portKeyword.value.trim().toLowerCase()
    return list.filter((item) => {
      if (portProtocol.value && item.protocol !== portProtocol.value) return false
      if (!kw) return true
      return [item.address, String(item.port ?? ''), item.process, String(item.pid ?? '')]
        .filter(Boolean)
        .some((text) => text!.toLowerCase().includes(kw))
    })
  })

  let request = 0
  async function loadDetail() {
    const id = ++request
    if (!session.projectId || !hostId.value) {
      detail.value = null
      return
    }
    loading.value = true
    loadError.value = false
    try {
      const data = await hostApi.detail(session.projectId, hostId.value)
      if (id === request) detail.value = data
    } catch {
      if (id !== request) return
      loadError.value = true
      detail.value = null
    } finally {
      if (id === request) loading.value = false
    }
  }

  watch([() => session.projectId, hostId], () => {
    controlVisible.value = false
    detail.value = null
    void loadDetail()
  }, { immediate: true })

  function goBack() {
    void router.push({ name: 'discovery-inventory' })
  }

  function sourceLabel(source: string): string {
    return HOST_SOURCE_LABEL[source] ?? '其他'
  }

  function roleLabel(role: string): string {
    return HOST_ROLE_LABEL[role] ?? '其他'
  }

  function middlewareLabel(type: string): string {
    return HOST_MIDDLEWARE_LABEL[type] ?? '其他'
  }

  function fieldLabel(field: string): string {
    return HOST_FIELD_LABEL[field] ?? '其他'
  }

  function samplingReason(reason: string): string {
    return SAMPLING_REASON_LABEL[reason] ?? '其他原因'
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

  function formatBytes(bytes: number | null | undefined): string {
    if (bytes == null || !Number.isFinite(bytes) || bytes < 0) return '—'
    const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB']
    let value = bytes
    let unit = 0
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024
      unit += 1
    }
    const text = unit === 0 ? String(value) : String(Number(value.toFixed(1)))
    return `${text} ${units[unit]}`
  }

  function rotationalLabel(rotational: boolean | null): string {
    if (rotational == null) return '—'
    return rotational ? '机械' : 'SSD'
  }

  function samplingLabel(status: string): string {
    return SAMPLING_STATUS_LABEL[status] ?? '未知状态'
  }

  function samplingTag(status: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return SAMPLING_STATUS_TAG[status] ?? 'info'
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>

<style scoped lang="scss">
  .detail-page {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .sampling-info {
    margin-bottom: 12px;
  }

  .overview-main {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  .overview-title-row {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
  }

  .overview-meta {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    align-items: center;
    font-size: 13px;
    color: var(--art-gray-600);
  }

  .meta-sep {
    color: var(--art-gray-400);
  }

  .updated-time {
    font-size: 12px;
    color: var(--art-gray-500);
  }

  .tabs-card {
    flex: 1;
  }

  .section-title {
    margin: 20px 0 10px;
    font-size: 14px;
    font-weight: 500;
    color: var(--art-gray-900);
  }

  .tab-toolbar {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-bottom: 12px;
  }

  .tab-search {
    width: 240px;
  }

  .tab-select {
    width: 120px;
  }

  .tag-list {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    align-items: center;
  }
</style>
