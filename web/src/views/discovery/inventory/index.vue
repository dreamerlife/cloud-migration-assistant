<!-- 资源清单（T2-11）：筛选、分页、列设置与主机详情抽屉 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">资源清单</h3>
        <div class="flex-c gap-2">
          <el-button
            v-if="activeTab === 'host'"
            v-perm="'TASK'"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="importVisible = true"
          >
            导入清单
          </el-button>
          <el-popover v-if="activeTab === 'host'" placement="bottom-end" :width="200" trigger="click">
            <template #reference>
              <el-button circle title="列设置" aria-label="列设置">
                <el-icon><IconSettings /></el-icon>
              </el-button>
            </template>
            <el-checkbox-group v-model="visibleColumnKeys" class="column-settings">
              <el-checkbox
                v-for="column in COLUMNS"
                :key="column.key"
                :value="column.key"
                :disabled="column.key === 'hostname'"
              >
                {{ column.label }}
              </el-checkbox>
            </el-checkbox-group>
          </el-popover>
          <el-popover v-if="activeTab === 'buckets'" placement="bottom-end" :width="200" trigger="click">
            <template #reference>
              <el-button circle title="列设置" aria-label="列设置">
                <el-icon><IconSettings /></el-icon>
              </el-button>
            </template>
            <el-checkbox-group v-model="bucketVisibleKeys" class="column-settings">
              <el-checkbox
                v-for="column in BUCKET_COLUMNS"
                :key="column.key"
                :value="column.key"
                :disabled="column.key === 'name'"
              >
                {{ column.label }}
              </el-checkbox>
            </el-checkbox-group>
          </el-popover>
        </div>
      </div>

      <el-tabs v-model="activeTab" class="inventory-tabs">
        <el-tab-pane label="主机" name="host">
              <div class="filter-row">
                <el-input
              v-model="filters.keyword"
              class="filter-keyword"
              placeholder="主机名 / IP"
              clearable
              @keyup.enter="search"
              @clear="search"
            />
            <el-select v-model="filters.source" class="filter-select" placeholder="来源" clearable>
              <el-option
                v-for="source in filterOptions.sources"
                :key="source"
                :label="sourceLabel(source)"
                :value="source"
              />
            </el-select>
            <el-select v-model="filters.appId" class="filter-select" placeholder="应用" clearable>
              <el-option
                v-for="app in filterOptions.applications"
                :key="app.id"
                :label="app.name"
                :value="app.id"
              />
            </el-select>
            <el-select v-model="filters.tag" class="filter-select" placeholder="标签" clearable>
              <el-option v-for="tag in filterOptions.tags" :key="tag" :label="tag" :value="tag" />
            </el-select>
            <el-select v-model="filters.powerStatus" class="filter-select" placeholder="运行状态" clearable>
              <el-option v-for="(label, value) in HOST_POWER_STATUS_LABEL" :key="value" :label="label" :value="value" />
            </el-select>
            <el-select v-model="filters.agentStatus" class="filter-select" placeholder="Agent 状态" clearable>
              <el-option v-for="(label, value) in HOST_AGENT_STATUS_LABEL" :key="value" :label="label" :value="value" />
            </el-select>
            <el-button type="primary" @click="search">查询</el-button>
            <el-button @click="resetFilters">重置</el-button>
          </div>

          <el-table v-loading="loading" :data="hosts" row-key="id">
            <el-table-column
              v-for="column in visibleColumns"
              :key="column.key"
              :label="column.label"
              :width="column.width"
              :min-width="column.minWidth"
            >
              <template #default="{ row }">
                <template v-if="column.key === 'hostname'">
                  <el-button link type="primary" @click="openDetail(row)">{{ row.hostname || '—' }}</el-button>
                </template>
                <template v-else-if="column.key === 'ip'">
                  <div>{{ row.ip || '—' }}</div>
                  <div v-if="row.publicIps?.length" class="public-ip-sub">
                    <el-tooltip v-if="row.publicIps.length > 1" :content="row.publicIps.join('、')" placement="top">
                      <span>公网 {{ row.publicIps[0] }} +{{ row.publicIps.length - 1 }}</span>
                    </el-tooltip>
                    <span v-else>公网 {{ row.publicIps[0] }}</span>
                  </div>
                </template>
                <HostStatusTag v-else-if="column.key === 'powerStatus'" :host="row" kind="power" />
                <HostStatusTag v-else-if="column.key === 'agentStatus'" :host="row" kind="agent" />
                <template v-else-if="column.key === 'os'">{{ osLabel(row) }}</template>
                <template v-else-if="column.key === 'spec'">{{ specLabel(row) }}</template>
                <template v-else-if="column.key === 'roles'">
                  <div class="tag-list">
                    <el-tag v-for="role in row.roles" :key="role" size="small">{{ roleLabel(role) }}</el-tag>
                    <span v-if="!row.roles.length">—</span>
                  </div>
                </template>
                <template v-else-if="column.key === 'sources'">
                  <div class="tag-list">
                    <el-tag v-for="source in row.sources" :key="source" size="small" type="info">
                      {{ sourceLabel(source) }}
                    </el-tag>
                    <span v-if="!row.sources.length">—</span>
                  </div>
                </template>
                <template v-else-if="column.key === 'app'">{{ row.appName || '—' }}</template>
                <template v-else-if="column.key === 'tags'">
                  <div class="tag-list">
                    <el-tag v-for="tag in row.flags" :key="tag" size="small" :type="hostFlagTagType(tag)">{{ tag }}</el-tag>
                    <span v-if="!row.flags.length">—</span>
                  </div>
                </template>
                <template v-else-if="column.key === 'updatedAt'">{{ formatTime(row.updatedAt) }}</template>
              </template>
            </el-table-column>
            <el-table-column label="操作" :width="session.can('TASK') ? 136 : 80" align="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openDetail(row)">详情</el-button>
                <template v-if="session.can('TASK') && hostAgentState(row) !== 'none'">
                  <el-tooltip v-if="agentControlDisabledReason(row)" :content="agentControlDisabledReason(row)" placement="top">
                    <span><el-button link type="primary" disabled>Agent</el-button></span>
                  </el-tooltip>
                  <el-button v-else link type="primary" :disabled="!row.ip" @click="controlHost = row">Agent</el-button>
                </template>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty v-if="loadError" description="加载失败">
                <el-button type="primary" @click="reload">重试</el-button>
              </el-empty>
              <el-empty v-else description="暂无主机" />
            </template>
          </el-table>

          <div class="pagination">
            <el-pagination
              :current-page="page"
              :page-size="size"
              :total="total"
              :page-sizes="[20, 50, 100]"
              layout="total, sizes, prev, pager, next"
              @current-change="onPageChange"
              @size-change="onSizeChange"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane v-if="canViewCloudResources" label="云资源" name="cloud">
          <CloudResourcesPanel v-if="activeTab === 'cloud'" :key="session.projectId" :project-id="session.projectId" />
        </el-tab-pane>
        <el-tab-pane v-if="canViewCloudResources" label="对象存储" name="buckets">
          <div class="filter-row">
            <el-input
              v-model="bucketFilters.keyword"
              class="filter-keyword"
              placeholder="桶名 / 地域"
              clearable
            />
            <el-select v-model="bucketFilters.provider" class="filter-select" placeholder="厂商" clearable>
              <el-option
                v-for="provider in bucketProviderOptions"
                :key="provider.value"
                :label="provider.label"
                :value="provider.value"
              />
            </el-select>
            <el-button :loading="bucketLoading" @click="loadBuckets">刷新</el-button>
          </div>

          <el-table v-loading="bucketLoading" :data="filteredBuckets" row-key="id" max-height="480">
            <el-table-column label="桶名" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.name || '—' }}</template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('provider')" label="厂商" width="80">
              <template #default="{ row }">{{ providerLabel(row.provider) }}</template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('region')" label="地域" min-width="140">
              <template #default="{ row }">
                <span :title="row.regionCode">{{ row.regionName }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('storageClass')" label="存储类型" width="120" show-overflow-tooltip>
              <template #default="{ row }">{{ row.storageClass || '—' }}</template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('objectCount')" label="对象数" width="90" align="right">
              <template #default="{ row }">
                {{ row.objectCount == null ? '—' : formatCount(row.objectCount) }}
              </template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('sizeBytes')" label="容量" width="100" align="right">
              <template #default="{ row }">
                {{ row.sizeBytes == null ? '—' : formatBytes(row.sizeBytes) }}
              </template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('source')" label="来源" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="row.source === 'customer_import' ? 'primary' : 'info'">
                  {{ row.source === 'customer_import' ? '客户导入' : '云 API 同步' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('createdAt')" label="创建时间" width="156">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column v-if="bucketVisibleKeys.includes('notes')" label="说明" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.notes || '—' }}</template>
            </el-table-column>
            <template #empty>
              <el-empty v-if="bucketLoadError" description="对象存储数据加载失败">
                <el-button type="primary" @click="loadBuckets">重试</el-button>
              </el-empty>
              <el-empty v-else description="暂无对象存储桶" />
            </template>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <AgentControlDialog v-if="controlHost && controlHost.projectId === session.projectId && session.can('TASK')"
      :host="controlHost" @close="controlHost = null" />
    <ImportInventoryDialog
      v-model="importVisible"
      :project-id="session.projectId"
      @applied="onImported"
    />
  </div>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import dayjs from 'dayjs'
  import IconSettings from '~icons/ri/settings-3-line'
  import {
    HOST_AGENT_STATUS_LABEL,
    HOST_POWER_STATUS_LABEL,
    HOST_ROLE_LABEL,
    HOST_SOURCE_LABEL,
    agentControlDisabledReason,
    hostAgentState,
    hostApi,
    hostFlagTagType,
    type HostFilterOptions,
    type HostQueryParams,
    type HostSummary
  } from '@/api/hosts'
  import {
    CLOUD_PROVIDER_LABEL,
    CLOUD_PROVIDER_OPTIONS,
    cloudRegionLabel,
    cloudSyncApi,
    type CloudResource
  } from '@/api/cloudSync'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'
  import AgentControlDialog from './AgentControlDialog.vue'
  import HostStatusTag from './HostStatusTag.vue'
  import CloudResourcesPanel from './CloudResourcesPanel.vue'
  import ImportInventoryDialog from './ImportInventoryDialog.vue'

  interface ColumnDef {
    key: string
    label: string
    width?: number
    minWidth?: number
  }

  const COLUMNS: ColumnDef[] = [
    { key: 'hostname', label: '主机名', minWidth: 120 },
    { key: 'ip', label: 'IP', width: 144 },
    { key: 'powerStatus', label: '运行状态', width: 92 },
    { key: 'agentStatus', label: 'Agent 状态', width: 104 },
    { key: 'os', label: '操作系统', minWidth: 132 },
    { key: 'spec', label: '规格', width: 90 },
    { key: 'roles', label: '角色', width: 86 },
    { key: 'sources', label: '来源', width: 100 },
    { key: 'app', label: '应用', minWidth: 120 },
    { key: 'tags', label: '标签', minWidth: 104 },
    { key: 'updatedAt', label: '更新时间', width: 160 }
  ]
  const DEFAULT_VISIBLE = ['hostname', 'ip', 'powerStatus', 'agentStatus', 'os', 'spec', 'roles', 'sources', 'tags']
  const BUCKET_COLUMNS: ColumnDef[] = [
    { key: 'name', label: '桶名' },
    { key: 'provider', label: '厂商' },
    { key: 'region', label: '地域' },
    { key: 'storageClass', label: '存储类型' },
    { key: 'objectCount', label: '对象数' },
    { key: 'sizeBytes', label: '容量' },
    { key: 'source', label: '来源' },
    { key: 'createdAt', label: '创建时间' },
    { key: 'notes', label: '说明' }
  ]
  const DEFAULT_BUCKET_VISIBLE = ['name', 'provider', 'region', 'objectCount', 'sizeBytes', 'source']

  const router = useRouter()
  const route = useRoute()
  const session = useSession()
  const controlHost = ref<HostSummary | null>(null)
  const activeTab = ref<'host' | 'cloud' | 'buckets'>('host')
  const canViewCloudResources = computed(() => session.can('VIEW'))

  const hosts = ref<HostSummary[]>([])
  const total = ref(0)
  const page = ref(1)
  const size = ref(20)
  const loading = ref(false)
  const loadError = ref(false)
  const visibleColumnKeys = ref<string[]>([...DEFAULT_VISIBLE])
  const visibleColumns = computed(() => COLUMNS.filter((column) => visibleColumnKeys.value.includes(column.key)))
  const bucketVisibleKeys = ref<string[]>([...DEFAULT_BUCKET_VISIBLE])

  const filters = reactive({
    keyword: '', source: '', appId: '', tag: '',
    powerStatus: undefined as HostQueryParams['powerStatus'],
    agentStatus: undefined as HostQueryParams['agentStatus']
  })
  const filterOptions = ref<HostFilterOptions>({ applications: [], sources: [], tags: [] })

  function buildParams(): HostQueryParams {
    const params: HostQueryParams = { page: page.value, size: size.value }
    const keyword = filters.keyword.trim()
    if (keyword) params.keyword = keyword
    if (filters.source) params.source = filters.source
    if (filters.appId) params.appId = filters.appId
    if (filters.tag) params.tag = filters.tag
    if (filters.powerStatus) params.powerStatus = filters.powerStatus
    if (filters.agentStatus) params.agentStatus = filters.agentStatus
    return params
  }

  async function loadHosts() {
    if (!session.projectId) {
      hosts.value = []
      total.value = 0
      return
    }
    loading.value = true
    loadError.value = false
    try {
      const result = await hostApi.list(session.projectId, buildParams())
      hosts.value = result.items ?? []
      total.value = result.total ?? 0
    } catch {
      loadError.value = true
      hosts.value = []
      total.value = 0
    } finally {
      loading.value = false
    }
  }

  async function loadFilters() {
    if (!session.projectId) {
      filterOptions.value = { applications: [], sources: [], tags: [] }
      return
    }
    try {
      const options = await hostApi.filters(session.projectId)
      filterOptions.value = {
        applications: options.applications ?? [],
        sources: options.sources ?? [],
        tags: options.tags ?? []
      }
    } catch {
      filterOptions.value = { applications: [], sources: [], tags: [] }
    }
  }

  async function reload() {
    await Promise.all([loadHosts(), loadFilters()])
  }

  function search() {
    page.value = 1
    void loadHosts()
  }

  function resetFilters() {
    filters.keyword = ''
    filters.source = ''
    filters.appId = ''
    filters.tag = ''
    filters.powerStatus = undefined
    filters.agentStatus = undefined
    search()
  }

  function onPageChange(value: number) {
    page.value = value
    void loadHosts()
  }

  function onSizeChange(value: number) {
    size.value = value
    page.value = 1
    void loadHosts()
  }

  // ---------- 对象存储（云 API 同步与导入补齐的 bucket 资源） ----------
  interface BucketPayload {
    provider?: string
    name?: string
    region?: string
    location?: string
    storage_class?: string
    storage_classes?: { class?: string }[]
    object_count?: number | null
    size_bytes?: number | null
    created_at?: string
    notes?: string[]
    source?: string
  }

  interface BucketRow {
    id: string
    provider: string
    name: string
    region: string
    regionCode: string
    regionName: string
    storageClass: string
    objectCount: number | null
    sizeBytes: number | null
    createdAt: string
    source: string
    notes: string
  }

  const bucketResources = ref<CloudResource[]>([])
  const bucketLoading = ref(false)
  const bucketLoadError = ref(false)
  const bucketLoaded = ref(false)
  const bucketFilters = reactive({ keyword: '', provider: '' })

  function parseBucketPayload(json: string): BucketPayload {
    if (!json) return {}
    try {
      const parsed = JSON.parse(json) as unknown
      return parsed && typeof parsed === 'object' ? (parsed as BucketPayload) : {}
    } catch {
      return {}
    }
  }

  const bucketRows = computed<BucketRow[]>(() =>
    bucketResources.value.map((resource) => {
      const payload = parseBucketPayload(resource.payloadJson ?? '')
      const classes = Array.isArray(payload.storage_classes)
        ? payload.storage_classes.map((item) => item.class).filter((item): item is string => !!item)
        : []
      const notes = Array.isArray(payload.notes)
        ? payload.notes.filter((note): note is string => typeof note === 'string')
        : []
      const rawCount = typeof payload.object_count === 'number' ? payload.object_count : null
      const rawSize = typeof payload.size_bytes === 'number' ? payload.size_bytes : null
      const rawCreatedAt = typeof payload.created_at === 'string' ? payload.created_at : ''
      // 旧版本节点可能写入零值时间（0001-01-01T00:00:00Z），视为缺失
      const createdAt = rawCreatedAt.startsWith('0001-01-01') ? '' : rawCreatedAt
      const provider = resource.provider || payload.provider || ''
      const region = String(payload.region || resource.region || '').trim()
      // 桶的实际位置可与账号枚举桶时使用的同步地域不同。
      const location = typeof payload.location === 'string' ? payload.location.trim() : ''
      const regionCode = provider === 'ctyun' ? region : location || region
      return {
        id: resource.id ?? resource.resourceId ?? '',
        provider,
        name: payload.name || resource.name || resource.resourceId || '',
        region,
        regionCode,
        regionName: cloudRegionLabel(provider, location || region),
        storageClass: payload.storage_class || classes.join(' / '),
        objectCount: rawCount,
        sizeBytes: rawSize,
        createdAt,
        source: payload.source === 'customer_import' ? 'customer_import' : 'cloud_api',
        notes: notes.join('；')
      }
    })
  )

  const bucketProviderOptions = computed(() => {
    const options = CLOUD_PROVIDER_OPTIONS.map((item) => ({ value: item.value as string, label: item.label }))
    const known = new Set(options.map((item) => item.value))
    for (const row of bucketRows.value) {
      if (row.provider && !known.has(row.provider)) {
        known.add(row.provider)
        options.push({ value: row.provider, label: CLOUD_PROVIDER_LABEL[row.provider] ?? '其他' })
      }
    }
    return options
  })

  const filteredBuckets = computed(() => {
    const keyword = bucketFilters.keyword.trim().toLowerCase()
    return bucketRows.value.filter((row) => {
      if (bucketFilters.provider && row.provider !== bucketFilters.provider) return false
      if (!keyword) return true
      return `${row.name} ${row.region} ${row.regionCode} ${row.regionName}`.toLowerCase().includes(keyword)
    })
  })

  async function loadBuckets() {
    if (!session.projectId) {
      bucketResources.value = []
      bucketLoaded.value = false
      return
    }
    bucketLoading.value = true
    bucketLoadError.value = false
    try {
      bucketResources.value =
        (await cloudSyncApi.listResources(session.projectId, { resourceKind: 'bucket' })) ?? []
      bucketLoaded.value = true
    } catch {
      bucketLoadError.value = true
      bucketResources.value = []
    } finally {
      bucketLoading.value = false
    }
  }

  watch(activeTab, (tab) => {
    if (tab === 'buckets' && !bucketLoaded.value && !bucketLoading.value) void loadBuckets()
  })

  watch(canViewCloudResources, (visible) => {
    if (!visible && activeTab.value !== 'host') activeTab.value = 'host'
  })

  watch(
    () => session.projectId,
    (projectId) => {
      controlHost.value = null
      if (!projectId) {
        hosts.value = []
        total.value = 0
        filterOptions.value = { applications: [], sources: [], tags: [] }
        bucketResources.value = []
        bucketLoaded.value = false
        bucketLoadError.value = false
        bucketFilters.keyword = ''
        bucketFilters.provider = ''
        return
      }
      page.value = 1
      bucketResources.value = []
      bucketLoaded.value = false
      bucketLoadError.value = false
      bucketFilters.keyword = ''
      bucketFilters.provider = ''
      void reload()
      if (activeTab.value === 'buckets') void loadBuckets()
    },
    { immediate: true }
  )

  // ---------- 主机详情 ----------
  function openDetail(row: HostSummary) {
    void router.push({ name: 'discovery-inventory-detail', params: { id: row.id } })
  }

  // ---------- 导入清单 ----------
  const importVisible = ref(false)

  function onImported() {
    void reload()
    if (bucketLoaded.value || bucketLoadError.value) void loadBuckets()
  }

  watch(
    () => route.query.import,
    (flag) => {
      if (flag !== '1') return
      if (session.projectId && session.can('TASK')) importVisible.value = true
      const query = { ...route.query }
      delete query.import
      void router.replace({ query })
    },
    { immediate: true }
  )

  function sourceLabel(source: string): string {
    return HOST_SOURCE_LABEL[source] ?? '其他'
  }

  function roleLabel(role: string): string {
    return HOST_ROLE_LABEL[role] ?? '其他'
  }

  function osLabel(host: HostSummary): string {
    if (!host.osName && !host.osVersion) return '—'
    return [host.osName, host.osVersion].filter(Boolean).join(' ')
  }

  function specLabel(host: HostSummary): string {
    if (host.vcpu == null && host.memGb == null) return '—'
    return `${host.vcpu ?? '—'}C / ${host.memGb ?? '—'}GB`
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }

  function providerLabel(provider: string): string {
    return (CLOUD_PROVIDER_LABEL[provider] ?? provider) || '—'
  }

  function formatCount(value: number): string {
    return value.toLocaleString('zh-CN')
  }

  function formatBytes(value: number): string {
    if (value < 1024) return `${value} B`
    const units = ['KB', 'MB', 'GB', 'TB', 'PB']
    let size = value / 1024
    let index = 0
    while (size >= 1024 && index < units.length - 1) {
      size /= 1024
      index += 1
    }
    return `${size.toFixed(2)} ${units[index]}`
  }
</script>

<style scoped lang="scss">
  .filter-row {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
    margin-bottom: 12px;
  }

  .filter-keyword {
    width: 190px;
  }

  .filter-select {
    width: 132px;
  }

  .column-settings {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .tag-list {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    align-items: center;
  }

  .public-ip-sub {
    font-size: 12px;
    line-height: 1.4;
    color: var(--el-text-color-secondary);
  }

  .pagination {
    display: flex;
    justify-content: flex-end;
    margin-top: 12px;
  }
</style>
