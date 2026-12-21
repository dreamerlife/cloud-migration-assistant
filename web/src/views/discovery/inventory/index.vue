<!-- 资源清单（T2-11）：筛选、分页、列设置与主机详情抽屉 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">资源清单</h3>
        <div class="flex-c gap-2">
          <el-button
            v-perm="'TASK'"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="importVisible = true"
          >
            导入清单
          </el-button>
          <el-popover placement="bottom-end" :width="200" trigger="click">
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
        </div>
      </div>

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
            <template v-else-if="column.key === 'ip'">{{ row.ip || '—' }}</template>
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
        <el-table-column label="操作" width="80" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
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
    </el-card>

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
    HOST_ROLE_LABEL,
    HOST_SOURCE_LABEL,
    hostApi,
    hostFlagTagType,
    type HostFilterOptions,
    type HostQueryParams,
    type HostSummary
  } from '@/api/hosts'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'
  import ImportInventoryDialog from './ImportInventoryDialog.vue'

  interface ColumnDef {
    key: string
    label: string
    width?: number
    minWidth?: number
  }

  const COLUMNS: ColumnDef[] = [
    { key: 'hostname', label: '主机名', minWidth: 150 },
    { key: 'ip', label: 'IP', width: 130 },
    { key: 'os', label: '操作系统', minWidth: 170 },
    { key: 'spec', label: '规格', width: 96 },
    { key: 'roles', label: '角色', width: 120 },
    { key: 'sources', label: '来源', width: 130 },
    { key: 'app', label: '应用', minWidth: 120 },
    { key: 'tags', label: '标签', minWidth: 120 },
    { key: 'updatedAt', label: '更新时间', width: 160 }
  ]
  const DEFAULT_VISIBLE = ['hostname', 'ip', 'os', 'spec', 'roles', 'sources', 'tags']

  const router = useRouter()
  const route = useRoute()
  const session = useSession()

  const hosts = ref<HostSummary[]>([])
  const total = ref(0)
  const page = ref(1)
  const size = ref(20)
  const loading = ref(false)
  const loadError = ref(false)
  const visibleColumnKeys = ref<string[]>([...DEFAULT_VISIBLE])
  const visibleColumns = computed(() => COLUMNS.filter((column) => visibleColumnKeys.value.includes(column.key)))

  const filters = reactive({ keyword: '', source: '', appId: '', tag: '' })
  const filterOptions = ref<HostFilterOptions>({ applications: [], sources: [], tags: [] })

  function buildParams(): HostQueryParams {
    const params: HostQueryParams = { page: page.value, size: size.value }
    const keyword = filters.keyword.trim()
    if (keyword) params.keyword = keyword
    if (filters.source) params.source = filters.source
    if (filters.appId) params.appId = filters.appId
    if (filters.tag) params.tag = filters.tag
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

  watch(
    () => session.projectId,
    (projectId) => {
      if (!projectId) {
        hosts.value = []
        total.value = 0
        filterOptions.value = { applications: [], sources: [], tags: [] }
        return
      }
      page.value = 1
      void reload()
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
    return HOST_SOURCE_LABEL[source] ?? source
  }

  function roleLabel(role: string): string {
    return HOST_ROLE_LABEL[role] ?? role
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
    width: 220px;
  }

  .filter-select {
    width: 150px;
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

  .pagination {
    display: flex;
    justify-content: flex-end;
    margin-top: 12px;
  }
</style>
