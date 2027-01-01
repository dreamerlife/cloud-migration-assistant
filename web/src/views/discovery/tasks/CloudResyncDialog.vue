<template>
  <el-dialog :model-value="true" title="再次同步" width="min(520px, 94vw)" :close-on-click-modal="false"
    :show-close="!busy" :close-on-press-escape="!busy" @close="emit('close')">
    <el-form label-width="96px">
      <el-form-item label="云厂商">{{ CLOUD_PROVIDER_LABEL[provider] ?? '—' }}</el-form-item>
      <el-form-item label="地域">
        <div class="regions">
          <span v-for="(region, index) in regions" :key="region" :title="region">
            {{ index ? '、' : '' }}{{ cloudRegionLabel(provider, region) }}
          </span>
        </div>
      </el-form-item>
      <el-form-item label="采集节点">
        {{ node?.name ?? '—' }}
        <el-tag v-if="!online" type="warning" class="ml-2">{{ node?.revoked ? '已注销' : '节点不可用' }}</el-tag>
      </el-form-item>
      <el-form-item label="性能周期">{{ task.options.perfDays }} 天</el-form-item>
      <el-form-item label="只读 AK" required>
        <div class="flex-c gap-2 w-full">
          <el-select v-model="alias" filterable clearable placeholder="选择凭据" :loading="loading" :disabled="busy || !online">
            <el-option v-for="item in available" :key="item.alias" :value="item.alias" :label="item.alias" />
          </el-select>
          <el-button :disabled="loading || busy || !online" @click="editing = true">录入凭据</el-button>
        </div>
        <el-button v-if="failed" link type="primary" @click="load">加载凭据失败，重试</el-button>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="busy" @click="emit('close')">取消</el-button>
      <el-button type="primary" :loading="busy" :disabled="!ready" @click="submit">开始同步</el-button>
    </template>
  </el-dialog>
  <CredentialDialog v-if="editing" v-model="editing" :project-id="task.projectId" :node-id="task.nodeId"
    method="cloud_api" @saved="onSaved" />
</template>

<script setup lang="ts">
  import { computed, onMounted, ref } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { CLOUD_PROVIDER_LABEL, cloudRegionLabel, cloudSyncApi } from '@/api/cloudSync'
  import { canResyncCloud, type CollectTask } from '@/api/collectTasks'
  import { credentialApi, type CredentialInfo } from '@/api/credentials'
  import type { NodeInfo } from '@/api/nodes'
  import { useSession } from '@/stores/session'
  import CredentialDialog from './CredentialDialog.vue'

  const { task, node } = defineProps<{ task: CollectTask; node?: NodeInfo }>()
  const emit = defineEmits<{ close: []; created: [] }>()
  const session = useSession()
  const provider = task.targets[0]?.split(':')[0] ?? ''
  const regions = task.targets.map(target => target.startsWith(provider + ':') ? target.slice(provider.length + 1) : '')
  const online = computed(() => node?.online && !node.revoked && node.mode === 'collect' && node.projectId === task.projectId)
  const alias = ref('')
  const editing = ref(false)
  const loading = ref(false)
  const failed = ref(false)
  const busy = ref(false)
  const credentials = ref<CredentialInfo[]>([])
  const available = computed(() => credentials.value.filter(item => item.nodeId === task.nodeId &&
    item.type === 'cloud_ak_sk' && (!item.cleanupStatus || item.cleanupStatus === 'ready') &&
    !(item.autoDelete && item.inUse)))
  const ready = computed(() => online.value && !busy.value && !loading.value && !editing.value &&
    session.can('TASK') && session.projectId === task.projectId && canResyncCloud(task) &&
    !!CLOUD_PROVIDER_LABEL[provider] && regions.every(Boolean) && !!alias.value &&
    available.value.some(item => item.alias === alias.value))

  async function load() {
    loading.value = true
    failed.value = false
    try {
      credentials.value = await credentialApi.list(task.projectId)
    } catch {
      failed.value = true
    } finally {
      loading.value = false
    }
  }

  onMounted(load)

  function onSaved(item: CredentialInfo) {
    editing.value = false
    credentials.value = [...credentials.value.filter(old => old.alias !== item.alias), item]
    alias.value = item.alias
  }

  async function submit() {
    if (!ready.value) return
    busy.value = true
    try {
      await cloudSyncApi.trigger(task.projectId, {
        sourceTaskId: task.id, provider, regions, nodeId: task.nodeId,
        perfDays: task.options.perfDays, credentialAlias: alias.value
      })
      if (session.projectId !== task.projectId) return
      ElMessage.success('已创建新的云 API 同步任务')
      emit('created')
    } catch {
      // 统一请求层显示失败原因，保留当前选择。
    } finally {
      busy.value = false
    }
  }
</script>

<style scoped>
  .regions { max-height: 120px; overflow: auto; overflow-wrap: anywhere; }
</style>
