<!-- 凭据管理抽屉（A-04）：复用凭据列表与删除，使用中禁删 -->
<template>
  <el-drawer v-model="visible" title="凭据管理" size="min(680px, 100vw)">
    <div v-loading="loading">
      <el-table :data="credentials" size="small" row-key="alias">
        <el-table-column prop="alias" label="别名" min-width="120" show-overflow-tooltip />
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ typeLabel(row.type) }}</template>
        </el-table-column>
        <el-table-column label="节点" min-width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ nodeName(row.nodeId) }}</template>
        </el-table-column>
        <el-table-column label="删除策略" width="90">
          <template #default="{ row }">{{ row.autoDelete ? '自动删除' : '保留' }}</template>
        </el-table-column>
        <el-table-column label="使用状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.inUse ? 'warning' : 'info'" size="small">
              {{ row.inUse ? '使用中' : '空闲' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" align="right">
          <template #default="{ row }">
            <el-tooltip :disabled="!row.inUse" content="凭据使用中" placement="top">
              <span>
                <el-button
                  link
                  type="danger"
                  :disabled="!session.can('TASK') || row.inUse || row.cleanupStatus === 'deleting'"
                  :title="session.can('TASK') ? '' : DENIED_TITLE"
                  @click="remove(row)"
                >
                  删除
                </el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无凭据" :image-size="64" />
        </template>
      </el-table>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { ElMessageBox } from 'element-plus/es/components/message-box/index'
  import { credentialApi, CREDENTIAL_TYPE_LABEL, type CredentialInfo, type CredentialType } from '@/api/credentials'
  import type { NodeInfo } from '@/api/nodes'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
    nodes: NodeInfo[]
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
  }>()

  const session = useSession()
  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const credentials = ref<CredentialInfo[]>([])
  const loading = ref(false)

  async function load() {
    if (!props.projectId) {
      credentials.value = []
      return
    }
    loading.value = true
    try {
      credentials.value = (await credentialApi.list(props.projectId)) ?? []
    } catch {
      credentials.value = []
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

  function typeLabel(type: string): string {
    return CREDENTIAL_TYPE_LABEL[type as CredentialType] ?? type
  }

  function nodeName(nodeId: string): string {
    return props.nodes.find((node) => node.id === nodeId)?.name ?? nodeId.slice(0, 8)
  }

  async function remove(row: CredentialInfo) {
    if (!props.projectId || !session.can('TASK') || row.inUse) return
    const confirmed = await ElMessageBox.confirm(`确认删除凭据 ${row.alias}？`, '删除凭据', { type: 'warning' })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    try {
      await credentialApi.remove(props.projectId, row.alias)
      ElMessage.success('凭据已删除')
      await load()
    } catch {
      // 错误提示由请求层统一给出
    }
  }
</script>
