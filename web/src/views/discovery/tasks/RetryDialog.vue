<template>
  <el-dialog :model-value="true" title="重试失败目标" width="min(560px, 94vw)" @close="emit('close')">
    <el-form label-width="96px">
      <el-form-item label="凭据">
        <el-select v-model="alias" :loading="loading" filterable placeholder="选择凭据">
          <el-option v-for="item in available" :key="item.alias" :value="item.alias" :label="item.alias" />
        </el-select>
      </el-form-item>
      <el-form-item label="失败目标">
        <el-checkbox :model-value="selected.length === targets.length"
          :indeterminate="selected.length > 0 && selected.length < targets.length"
          @change="selected = $event ? [...targets] : []">全选 ({{ selected.length }}/{{ targets.length }})</el-checkbox>
        <el-checkbox-group v-model="selected" class="targets">
          <el-checkbox v-for="target in targets" :key="target" :value="target">
            <span :title="target">{{ task.method === 'cloud_api' ? cloudTargetLabel(target) : target }}</span>
          </el-checkbox>
        </el-checkbox-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="emit('close')">取消</el-button>
      <el-button type="primary" :loading="busy" :disabled="!selected.length || !validCredential || !session.can('TASK')"
        @click="submit">确认重试</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, onMounted, ref } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { credentialApi, type CredentialInfo } from '@/api/credentials'
  import { cloudTargetLabel } from '@/api/cloudSync'
  import { taskApi, type CollectTask } from '@/api/collectTasks'
  import { useSession } from '@/stores/session'

  const { task } = defineProps<{ task: CollectTask }>()
  const emit = defineEmits<{ close: []; created: [] }>()
  const session = useSession()
  const targets = [...new Set(task.failures.map(item => item.target.trim()).filter(Boolean))]
  const selected = ref([...targets])
  const alias = ref(task.options.credentialAlias)
  const credentials = ref<CredentialInfo[]>([])
  const loading = ref(false)
  const busy = ref(false)
  const available = computed(() => credentials.value.filter(item => {
    if (item.nodeId !== task.nodeId || (item.cleanupStatus && item.cleanupStatus !== 'ready')) return false
    if ((task.options.samplingEnabled || task.method === 'agent') && item.autoDelete) return false
    if (task.method === 'cloud_api') return item.type === 'cloud_ak_sk'
    if (task.method === 'winrm') return item.type === 'winrm_password'
    if (task.method === 'agent' && !task.options.jumpHosts.length && item.type === 'winrm_password') return true
    return item.type === 'ssh_password' || item.type === 'ssh_key'
  }))
  const validCredential = computed(() => available.value.some(item => item.alias === alias.value))
  onMounted(async () => {
    loading.value = true
    try {
      credentials.value = await credentialApi.list(task.projectId)
      if (!validCredential.value) alias.value = ''
    } catch {
      alias.value = ''
    } finally {
      loading.value = false
    }
  })

  async function submit() {
    if (busy.value || !validCredential.value || !session.can('TASK') || session.projectId !== task.projectId || !selected.value.length) return
    busy.value = true
    try {
      await taskApi.retry(task.projectId, task.id, { targets: selected.value, credentialAlias: alias.value })
      if (session.projectId !== task.projectId) return
      ElMessage.success('已创建重试任务')
      emit('created')
    } catch {
      // 统一请求层显示错误，保留选择。
    } finally {
      busy.value = false
    }
  }
</script>

<style scoped>
  .targets { display: grid; width: 100%; max-height: 320px; overflow: auto; }
</style>
