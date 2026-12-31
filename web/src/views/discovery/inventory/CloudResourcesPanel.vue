<template>
  <div class="filters">
    <el-select v-model="kind" aria-label="资源类型" style="width: 176px">
      <el-option v-for="(label, value) in kinds" :key="value" :label="label" :value="value" />
    </el-select>
    <el-select v-model="provider" clearable placeholder="厂商" style="width: 160px">
      <el-option v-for="item in CLOUD_PROVIDER_OPTIONS" :key="item.value" v-bind="item" />
    </el-select>
    <el-select v-model="region" clearable filterable placeholder="地域" style="width: 190px">
      <el-option v-for="value in regions" :key="value" :label="value" :value="value" />
    </el-select>
    <el-input v-model="keyword" clearable placeholder="名称或资源 ID" style="width: 220px" />
    <el-button :loading="loading" @click="load">刷新</el-button>
  </div>
  <el-table v-loading="loading" :data="rows" row-key="id" max-height="480">
    <el-table-column prop="name" label="名称" min-width="160" show-overflow-tooltip />
    <el-table-column prop="resourceId" label="资源 ID" min-width="180" show-overflow-tooltip />
    <el-table-column label="厂商" width="110">
      <template #default="{ row }">{{ CLOUD_PROVIDER_LABEL[row.provider] || row.provider }}</template>
    </el-table-column>
    <el-table-column prop="region" label="地域" min-width="130" show-overflow-tooltip />
    <el-table-column label="同步时间" width="170">
      <template #default="{ row }">{{ row.syncedAt ? dayjs(row.syncedAt).format('YYYY-MM-DD HH:mm:ss') : '—' }}</template>
    </el-table-column>
    <el-table-column label="操作" width="84">
      <template #default="{ row }"><el-button link type="primary" @click="showDetail(row)">详情</el-button></template>
    </el-table-column>
    <template #empty>
      <el-empty :description="failed ? '云资源加载失败' : '暂无数据'" :image-size="64">
        <el-button v-if="failed" @click="load">重试</el-button>
      </el-empty>
    </template>
  </el-table>
  <el-pagination v-if="filtered.length > size" v-model:current-page="page" :total="filtered.length"
    :page-size="size" layout="total, prev, pager, next" class="mt-3" />
  <el-dialog
    v-model="detailOpen"
    :title="kinds[kind]"
    width="min(560px, 94vw)"
    align-center
    append-to-body
    destroy-on-close
    @closed="selected = null"
  >
    <div v-if="selected" class="resource-detail">
      <el-descriptions :column="1" label-width="104px" border>
        <el-descriptions-item label="名称">{{ selected.name || '—' }}</el-descriptions-item>
        <el-descriptions-item label="资源 ID">{{ selected.resourceId }}</el-descriptions-item>
        <el-descriptions-item v-for="field in fields" :key="field.label" :label="field.label">
          {{ field.value }}
        </el-descriptions-item>
      </el-descriptions>
      <el-empty v-if="!fields.length" description="暂无扩展信息" :image-size="64" />
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import { CLOUD_PROVIDER_LABEL, CLOUD_PROVIDER_OPTIONS, cloudSyncApi, type CloudResource } from '@/api/cloudSync'

  const props = defineProps<{ projectId: string }>()
  const kinds = {
    disk: '云盘', vpc: 'VPC', subnet: '子网', security_group: '安全组',
    load_balancer: '负载均衡', eip: '弹性公网 IP'
  }
  const labels: Record<string, string> = {
    zone: '可用区', status: '状态', type: '类型', instance_id: '实例 ID', size_gb: '容量 (GB)',
    encrypted: '加密', cidr: '网段', is_default: '默认 VPC', vpc_id: 'VPC ID', available_ips: '可用 IP 数',
    description: '描述', address: '地址', addresses: '地址列表', subnet_id: '子网 ID',
    instance_type: '实例类型', bandwidth_mbps: '带宽 (Mbps)', created_at: '创建时间'
  }
  const kind = ref<keyof typeof kinds>('disk')
  const provider = ref('')
  const region = ref('')
  const keyword = ref('')
  const loading = ref(false)
  const failed = ref(false)
  const resources = ref<CloudResource[]>([])
  const detailOpen = ref(false)
  const selected = ref<CloudResource | null>(null)
  function showDetail(row: CloudResource) {
    selected.value = row
    detailOpen.value = true
  }
  const fields = computed(() => {
    let data: Record<string, unknown>
    try {
      data = JSON.parse(selected.value?.payloadJson || '{}')
    } catch {
      return []
    }
    return Object.entries(labels).flatMap(([key, label]) => {
      const value = data?.[key]
      if (value == null || value === '' || (key === 'created_at' && String(value).startsWith('0001-'))) return []
      const text = key === 'created_at' ? formatTime(String(value))
        : Array.isArray(value) ? value.join('、') : typeof value === 'boolean' ? (value ? '是' : '否') : String(value)
      return [{ label, value: text }]
    })
  })
  function formatTime(value: string): string {
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
  const regions = computed(() => [...new Set(resources.value.flatMap(r => r.region ? [r.region] : []))].sort())
  const size = 20
  const page = ref(1)
  const filtered = computed(() => resources.value.filter(r =>
    (!region.value || r.region === region.value) &&
    [r.name, r.resourceId].some(v => (v ?? '').toLowerCase().includes(keyword.value.trim().toLowerCase()))
  ))
  const rows = computed(() => filtered.value.slice((page.value - 1) * size, page.value * size))
  let request = 0
  async function load() {
    const id = ++request
    loading.value = true
    failed.value = false
    resources.value = []
    detailOpen.value = false
    page.value = 1
    try {
      const data = await cloudSyncApi.listResources(props.projectId, {
        resourceKind: kind.value, provider: provider.value || undefined
      })
      if (id === request) resources.value = data
    } catch {
      if (id === request) failed.value = true
    } finally {
      if (id === request) loading.value = false
    }
  }
  watch([kind, provider], () => {
    region.value = ''
    void load()
  }, { immediate: true })
  watch([region, keyword], () => { page.value = 1 })
</script>

<style scoped>
  .filters { display: flex; gap: 12px; flex-wrap: wrap; margin-bottom: 16px; }

  .resource-detail {
    max-height: 70vh;
    max-height: 70dvh;
    overflow-y: auto;
    overscroll-behavior: contain;
  }

  .resource-detail :deep(.el-descriptions__table) { table-layout: fixed; }
  .resource-detail :deep(.el-descriptions__content) {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
</style>
