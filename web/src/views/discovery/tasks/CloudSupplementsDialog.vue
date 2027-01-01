<!-- 云 API 缺失项弹窗（T3-10）：缺失项、补齐来源与补齐入口 · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog v-model="visible" title="云 API 缺失项" width="1040px" :close-on-click-modal="false">
    <div class="supplement-toolbar">
      <el-select v-model="provider" class="provider-select" placeholder="全部云厂商" clearable>
        <el-option
          v-for="item in CLOUD_PROVIDER_OPTIONS"
          :key="item.value"
          :label="item.label"
          :value="item.value"
        />
      </el-select>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-table v-loading="loading" :data="items" size="small" max-height="420">
      <el-table-column label="厂商" width="86">
        <template #default="{ row }">{{ providerLabel(row.provider) }}</template>
      </el-table-column>
      <el-table-column label="地域" min-width="120">
        <template #default="{ row }"><span :title="row.region">{{ cloudRegionLabel(row.provider, row.region) }}</span></template>
      </el-table-column>
      <el-table-column label="缺失项" min-width="170">
        <template #default="{ row }">{{ row.item || '—' }}</template>
      </el-table-column>
      <el-table-column label="原因" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.reason || '—' }}</template>
      </el-table-column>
      <el-table-column label="补齐来源" width="116">
        <template #default="{ row }">
          <el-tag size="small" :type="fallbackTag(row.fallback)">
            {{ fallbackLabel(row.fallback) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="160">
        <template #default="{ row }">{{ formatTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="104" align="right">
        <template #default="{ row }">
          <el-button
            v-if="row.fallback === 'host_collect'"
            v-perm="'TASK'"
            link
            type="primary"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="emit('host-collect', row)"
          >
            主机内采集
          </el-button>
          <el-button
            v-else-if="row.fallback === 'customer_import'"
            v-perm="'TASK'"
            link
            type="primary"
            :disabled="!session.can('TASK')"
            :title="session.can('TASK') ? '' : DENIED_TITLE"
            @click="emit('customer-import', row)"
          >
            导入补齐
          </el-button>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty v-if="loadError" description="加载失败">
          <el-button type="primary" @click="load">重试</el-button>
        </el-empty>
        <el-empty v-else description="暂无缺失项" />
      </template>
    </el-table>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import {
    CLOUD_PROVIDER_LABEL,
    CLOUD_PROVIDER_OPTIONS,
    CLOUD_SUPPLEMENT_FALLBACK_LABEL,
    CLOUD_SUPPLEMENT_FALLBACK_TAG,
    cloudRegionLabel,
    cloudSyncApi,
    type CloudSupplement
  } from '@/api/cloudSync'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
    refreshKey?: number
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'host-collect', item: CloudSupplement): void
    (e: 'customer-import', item: CloudSupplement): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const session = useSession()
  const provider = ref('')
  const items = ref<CloudSupplement[]>([])
  const loading = ref(false)
  const loadError = ref(false)

  async function load() {
    if (!props.projectId) {
      items.value = []
      return
    }
    loading.value = true
    loadError.value = false
    try {
      items.value = (await cloudSyncApi.listSupplements(props.projectId, provider.value || undefined)) ?? []
    } catch {
      loadError.value = true
      items.value = []
    } finally {
      loading.value = false
    }
  }

  watch(
    () => props.modelValue,
    (open) => {
      if (open) void load()
    },
    { immediate: true }
  )

  watch(provider, () => {
    if (props.modelValue) void load()
  })

  watch(
    () => props.refreshKey,
    () => {
      if (props.modelValue) void load()
    }
  )

  function providerLabel(value?: string): string {
    return CLOUD_PROVIDER_LABEL[value ?? ''] ?? value ?? '—'
  }

  function fallbackLabel(value?: string): string {
    return CLOUD_SUPPLEMENT_FALLBACK_LABEL[value ?? ''] ?? value ?? '—'
  }

  function fallbackTag(value?: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
    return CLOUD_SUPPLEMENT_FALLBACK_TAG[value ?? ''] ?? 'info'
  }

  function formatTime(value?: string): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>

<style scoped lang="scss">
  .supplement-toolbar {
    display: flex;
    gap: 8px;
    align-items: center;
    justify-content: flex-end;
    margin-bottom: 12px;
  }

  .provider-select {
    width: 160px;
  }
</style>
