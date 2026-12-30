<!-- 导入清单弹窗（T3-10）：模板下载、文件上传、四类结果与冲突逐条选择 · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog
    v-model="visible"
    title="导入清单"
    width="980px"
    :close-on-click-modal="false"
    @closed="resetState"
  >
    <div class="import-toolbar">
      <div class="flex-c gap-2">
        <el-button :loading="downloading" @click="downloadTemplate">下载模板</el-button>
        <el-button @click="pickFile">选择文件</el-button>
        <input
          ref="fileInput"
          class="file-input"
          type="file"
          accept=".xlsx,.csv"
          @change="onFileChange"
        />
        <span class="file-name">{{ selectedFile?.name || '—' }}</span>
      </div>
      <el-button
        v-perm="'TASK'"
        type="primary"
        :loading="uploading"
        :disabled="!selectedFile || !session.can('TASK')"
        :title="session.can('TASK') ? '' : DENIED_TITLE"
        @click="upload"
      >
        上传并比对
      </el-button>
    </div>

    <template v-if="summary">
      <div class="summary-bar">
        <span class="file-name">{{ summary.filename || '—' }}</span>
        <el-tag size="small" type="info">总行数 {{ summary.totalRows ?? 0 }}</el-tag>
        <el-tag v-if="summary.bucketRowCount" size="small" type="info">
          对象存储桶 {{ summary.bucketRowCount }}
        </el-tag>
        <el-tag v-if="applyResult" size="small" type="success">已合并</el-tag>
      </div>

      <el-tabs v-model="activeTab">
        <el-tab-pane
          :label="`${INVENTORY_CATEGORY_LABEL.matched} (${summary.matchedCount ?? 0})`"
          name="matched"
        >
          <el-table :data="summary.matched ?? []" size="small" max-height="320">
            <el-table-column label="行号" width="70">
              <template #default="{ row }">{{ row.row?.rowNumber ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="IP" min-width="130">
              <template #default="{ row }">{{ row.ip || row.row?.ip || '—' }}</template>
            </el-table-column>
            <el-table-column label="主机名" min-width="150">
              <template #default="{ row }">{{ row.hostname || row.row?.hostname || '—' }}</template>
            </el-table-column>
            <el-table-column label="所属应用" min-width="140">
              <template #default="{ row }">{{ row.row?.appName || '—' }}</template>
            </el-table-column>
            <el-table-column label="环境" width="90">
              <template #default="{ row }">{{ row.row?.env || '—' }}</template>
            </el-table-column>
            <el-table-column label="业务负责人" width="110">
              <template #default="{ row }">{{ row.row?.owner || '—' }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane
          :label="`${INVENTORY_CATEGORY_LABEL.uncollected} (${summary.uncollectedCount ?? 0})`"
          name="uncollected"
        >
          <el-table :data="summary.uncollected ?? []" size="small" max-height="320">
            <el-table-column label="行号" width="70">
              <template #default="{ row }">{{ row.row?.rowNumber ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="IP" min-width="130">
              <template #default="{ row }">{{ row.ip || row.row?.ip || '—' }}</template>
            </el-table-column>
            <el-table-column label="主机名" min-width="150">
              <template #default="{ row }">{{ row.hostname || row.row?.hostname || '—' }}</template>
            </el-table-column>
            <el-table-column label="所属应用" min-width="140">
              <template #default="{ row }">{{ row.row?.appName || '—' }}</template>
            </el-table-column>
            <el-table-column label="环境" width="90">
              <template #default="{ row }">{{ row.row?.env || '—' }}</template>
            </el-table-column>
            <el-table-column label="业务负责人" width="110">
              <template #default="{ row }">{{ row.row?.owner || '—' }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane
          :label="`${INVENTORY_CATEGORY_LABEL.extra} (${summary.extraCount ?? 0})`"
          name="extra"
        >
          <el-table :data="summary.extra ?? []" size="small" max-height="320">
            <el-table-column label="IP" min-width="140">
              <template #default="{ row }">{{ row.ip || '—' }}</template>
            </el-table-column>
            <el-table-column label="主机名" min-width="180">
              <template #default="{ row }">{{ row.hostname || '—' }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane
          :label="`${INVENTORY_CATEGORY_LABEL.conflict} (${summary.conflictCount ?? 0})`"
          name="conflict"
        >
          <el-table v-if="conflictRows.length" :data="conflictRows" size="small" max-height="320">
            <el-table-column label="主机" min-width="150">
              <template #default="{ row }">{{ row.hostLabel }}</template>
            </el-table-column>
            <el-table-column label="字段" width="100">
              <template #default="{ row }">{{ fieldLabel(row.field) }}</template>
            </el-table-column>
            <el-table-column label="采集值" min-width="140">
              <template #default="{ row }">{{ row.collectedValue || '—' }}</template>
            </el-table-column>
            <el-table-column label="清单值" min-width="140">
              <template #default="{ row }">{{ row.importValue || '—' }}</template>
            </el-table-column>
            <el-table-column label="选择" width="190">
              <template #default="{ row }">
                <el-radio-group v-model="decisions[row.decisionKey]">
                  <el-radio value="collected">采集值</el-radio>
                  <el-radio value="import">清单值</el-radio>
                </el-radio-group>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="暂无冲突" :image-size="64" />
        </el-tab-pane>
      </el-tabs>

      <div v-if="applyResult" class="apply-result">
        <el-tag size="small">新增主机 {{ applyResult.createdHosts ?? 0 }}</el-tag>
        <el-tag size="small">清单外 {{ applyResult.flaggedExtra ?? 0 }}</el-tag>
        <el-tag size="small">冲突处理 {{ applyResult.resolvedConflicts ?? 0 }}</el-tag>
        <el-tag size="small">对象存储桶 {{ applyResult.importedBuckets ?? 0 }}</el-tag>
      </div>
    </template>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button
        v-if="summary && !applyResult"
        v-perm="'TASK'"
        type="primary"
        :loading="applying"
        :disabled="!session.can('TASK')"
        :title="session.can('TASK') ? '' : DENIED_TITLE"
        @click="confirmMerge"
      >
        确认合并
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import {
    INVENTORY_CATEGORY_LABEL,
    INVENTORY_FIELD_LABEL,
    inventoryImportApi,
    type InventoryConflictChoice,
    type InventoryImportApplyResult,
    type InventoryImportDecision,
    type InventoryImportSummary
  } from '@/api/inventoryImports'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'
  import { saveBlob } from '@/utils/download'

  interface ConflictRow {
    decisionKey: string
    itemKey: string
    field: string
    hostLabel: string
    collectedValue: string
    importValue: string
  }

  const props = defineProps<{
    modelValue: boolean
    projectId: string
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'applied'): void
  }>()

  const session = useSession()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const fileInput = ref<HTMLInputElement | null>(null)
  const selectedFile = ref<File | null>(null)
  const summary = ref<InventoryImportSummary | null>(null)
  const applyResult = ref<InventoryImportApplyResult | null>(null)
  const activeTab = ref('matched')
  const decisions = reactive<Record<string, InventoryConflictChoice>>({})
  const uploading = ref(false)
  const applying = ref(false)
  const downloading = ref(false)

  const conflictRows = computed<ConflictRow[]>(() => {
    const rows: ConflictRow[] = []
    for (const item of summary.value?.conflicts ?? []) {
      const itemKey = item.key ?? ''
      const rowNumber = item.row?.rowNumber
      const hostLabel = item.ip || item.hostname || item.row?.ip || item.row?.hostname
        || (rowNumber != null ? `第 ${rowNumber} 行` : '—')
      for (const conflict of item.conflicts ?? []) {
        const field = conflict.field ?? ''
        rows.push({
          decisionKey: `${itemKey}:${field}`,
          itemKey,
          field,
          hostLabel,
          collectedValue: conflict.collectedValue ?? '',
          importValue: conflict.importValue ?? ''
        })
      }
    }
    return rows
  })

  watch(summary, (value) => {
    for (const key of Object.keys(decisions)) delete decisions[key]
    if (!value) return
    for (const item of value.conflicts ?? []) {
      for (const conflict of item.conflicts ?? []) {
        decisions[`${item.key ?? ''}:${conflict.field ?? ''}`] = 'collected'
      }
    }
  })

  function fieldLabel(field: string): string {
    return INVENTORY_FIELD_LABEL[field] ?? field
  }

  function pickFile() {
    fileInput.value?.click()
  }

  function onFileChange(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0] ?? null
    if (!file) return
    selectedFile.value = file
    summary.value = null
    applyResult.value = null
    activeTab.value = 'matched'
    input.value = ''
  }

  async function downloadTemplate() {
    if (downloading.value) return
    downloading.value = true
    try {
      const blob = await inventoryImportApi.downloadTemplate()
      saveBlob(blob, 'cma-inventory-template.xlsx')
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      downloading.value = false
    }
  }

  async function upload() {
    if (!props.projectId || !selectedFile.value || uploading.value) return
    uploading.value = true
    try {
      summary.value = await inventoryImportApi.upload(props.projectId, selectedFile.value)
      applyResult.value = null
      activeTab.value = 'matched'
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      uploading.value = false
    }
  }

  async function confirmMerge() {
    if (!props.projectId || !summary.value?.id || applying.value || !session.can('TASK')) return
    const payload: InventoryImportDecision[] = conflictRows.value.map((row) => ({
      key: row.itemKey,
      field: row.field,
      choice: decisions[row.decisionKey] ?? 'collected'
    }))
    applying.value = true
    try {
      applyResult.value = await inventoryImportApi.apply(props.projectId, summary.value.id, payload)
      ElMessage.success('清单已合并')
      emit('applied')
    } catch {
      // 错误提示由请求层统一给出
    } finally {
      applying.value = false
    }
  }

  function resetState() {
    selectedFile.value = null
    summary.value = null
    applyResult.value = null
    activeTab.value = 'matched'
    for (const key of Object.keys(decisions)) delete decisions[key]
    if (fileInput.value) fileInput.value.value = ''
  }
</script>

<style scoped lang="scss">
  .import-toolbar {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 12px;
  }

  .file-input {
    display: none;
  }

  .file-name {
    max-width: 260px;
    overflow: hidden;
    font-size: 13px;
    color: var(--art-gray-700);
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .summary-bar {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
    margin-bottom: 4px;
  }

  .apply-result {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
    margin-top: 12px;
  }
</style>
