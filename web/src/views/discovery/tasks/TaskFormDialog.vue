<!-- 新建采集任务弹窗（T2-10）：方式/节点/目标/凭据/跳板机/采集项/性能周期/并发 · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog v-model="visible" title="新建采集任务" width="720px" :close-on-click-modal="false">
    <el-form :model="form" label-width="96px">
      <el-form-item label="任务名称" :error="fieldErrors.name">
        <el-input v-model="form.name" maxlength="128" placeholder="生产采集" autocomplete="off" />
      </el-form-item>
      <el-form-item label="采集方式">
        <el-radio-group v-model="form.method">
          <el-radio-button value="ssh">SSH</el-radio-button>
          <el-radio-button value="winrm">WinRM</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="采集节点" :error="fieldErrors.nodeId">
        <el-select v-model="form.nodeId" class="w-full" placeholder="选择节点">
          <el-option
            v-for="node in collectNodes"
            :key="node.id"
            :label="node.online ? node.name : `${node.name}（离线）`"
            :value="node.id"
            :disabled="!node.online"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="目标" :error="fieldErrors.targets">
        <el-input
          v-model="form.targetsText"
          type="textarea"
          :rows="4"
          placeholder="10.0.0.1, 10.0.0.0/24, web-01"
        />
      </el-form-item>
      <el-form-item label="凭据" :error="fieldErrors.credentialAlias">
        <div class="field-row">
          <el-select v-model="form.credentialAlias" class="field-grow" placeholder="选择凭据">
            <el-option
              v-for="credential in mainCredentialOptions"
              :key="credential.alias"
              :label="credential.alias"
              :value="credential.alias"
            />
          </el-select>
          <el-button :disabled="!form.nodeId" :title="form.nodeId ? '' : '请先选择采集节点'" @click="openCredential">
            录入凭据
          </el-button>
        </div>
      </el-form-item>
      <el-form-item v-if="form.method === 'ssh'" label="跳板机" :error="fieldErrors.jumpHosts">
        <div class="jump-list">
          <div v-for="(jump, index) in form.jumpHosts" :key="index" class="jump-row">
            <el-input v-model="jump.address" placeholder="host:port" />
            <el-select v-model="jump.credentialAlias" class="jump-credential" placeholder="凭据">
              <el-option
                v-for="credential in jumpCredentialOptions"
                :key="credential.alias"
                :label="credential.alias"
                :value="credential.alias"
              />
            </el-select>
            <el-button link type="danger" title="移除" aria-label="移除跳板机" @click="removeJump(index)">
              <el-icon><IconDelete /></el-icon>
            </el-button>
          </div>
          <el-button :disabled="form.jumpHosts.length >= 8" @click="addJump">添加跳板机</el-button>
        </div>
      </el-form-item>
      <el-form-item label="采集项" :error="fieldErrors.items">
        <el-checkbox-group v-model="form.items">
          <el-checkbox v-for="item in COLLECT_ITEM_OPTIONS" :key="item.value" :value="item.value">
            {{ item.label }}
          </el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item label="性能周期" :error="fieldErrors.perfDays">
        <el-radio-group v-model="form.perfDays">
          <el-radio-button :value="7">7 天</el-radio-button>
          <el-radio-button :value="14">14 天</el-radio-button>
          <el-radio-button :value="30">30 天</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="并发" :error="fieldErrors.concurrency">
        <el-input-number v-model="form.concurrency" :min="1" :max="200" />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="creating" @click="submit">创建</el-button>
    </template>

    <CredentialDialog
      v-model="credentialVisible"
      :project-id="projectId"
      :node-id="form.nodeId"
      :method="form.method"
      @saved="onCredentialSaved"
    />
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import IconDelete from '~icons/ri/delete-bin-line'
  import type { NodeInfo } from '@/api/nodes'
  import { credentialApi, type CredentialInfo, type CredentialType } from '@/api/credentials'
  import {
    COLLECT_ITEM_OPTIONS,
    taskApi,
    type CollectMethod,
    type CollectTask,
    type CollectTaskPayload
  } from '@/api/collectTasks'
  import { extractFieldErrors } from '@/api/error'
  import CredentialDialog from './CredentialDialog.vue'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
    nodes: NodeInfo[]
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'created', task: CollectTask): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  interface JumpFormRow {
    address: string
    credentialAlias: string
  }

  const form = reactive({
    name: '',
    method: 'ssh' as CollectMethod,
    nodeId: '',
    targetsText: '',
    credentialAlias: '',
    jumpHosts: [] as JumpFormRow[],
    items: COLLECT_ITEM_OPTIONS.map((item) => item.value) as string[],
    perfDays: 7,
    concurrency: 50
  })
  const fieldErrors = ref<Record<string, string>>({})
  const creating = ref(false)
  const credentials = ref<CredentialInfo[]>([])
  const credentialVisible = ref(false)

  const collectNodes = computed(() => props.nodes.filter((node) => node.mode === 'collect' && !node.revoked))

  function compatible(type: CredentialType, method: CollectMethod): boolean {
    if (method === 'winrm') return type === 'winrm_password'
    return type === 'ssh_password' || type === 'ssh_key'
  }

  const nodeCredentials = computed(() => credentials.value.filter((item) => item.nodeId === form.nodeId))
  const mainCredentialOptions = computed(() =>
    nodeCredentials.value.filter((item) => compatible(item.type, form.method))
  )
  const jumpCredentialOptions = computed(() =>
    nodeCredentials.value.filter((item) => item.type === 'ssh_password' || item.type === 'ssh_key')
  )

  async function loadCredentials() {
    if (!props.projectId) {
      credentials.value = []
      return
    }
    try {
      credentials.value = await credentialApi.list(props.projectId)
    } catch {
      credentials.value = []
    }
  }

  function resetForm() {
    form.name = ''
    form.method = 'ssh'
    form.nodeId = ''
    form.targetsText = ''
    form.credentialAlias = ''
    form.jumpHosts = []
    form.items = COLLECT_ITEM_OPTIONS.map((item) => item.value)
    form.perfDays = 7
    form.concurrency = 50
    fieldErrors.value = {}
    credentialVisible.value = false
  }

  watch(
    () => props.modelValue,
    (open) => {
      if (!open) return
      resetForm()
      void loadCredentials()
    },
    { immediate: true }
  )

  watch(
    () => form.nodeId,
    () => {
      if (!mainCredentialOptions.value.some((item) => item.alias === form.credentialAlias)) {
        form.credentialAlias = ''
      }
      for (const jump of form.jumpHosts) jump.credentialAlias = ''
    }
  )

  watch(
    () => form.method,
    (method) => {
      if (method === 'winrm') form.jumpHosts = []
      if (!mainCredentialOptions.value.some((item) => item.alias === form.credentialAlias)) {
        form.credentialAlias = ''
      }
    }
  )

  function addJump() {
    if (form.jumpHosts.length >= 8) return
    form.jumpHosts.push({ address: '', credentialAlias: '' })
  }

  function removeJump(index: number) {
    form.jumpHosts.splice(index, 1)
  }

  function openCredential() {
    if (!form.nodeId) return
    credentialVisible.value = true
  }

  async function onCredentialSaved(saved: CredentialInfo) {
    await loadCredentials()
    if (saved.nodeId === form.nodeId && compatible(saved.type, form.method)) {
      form.credentialAlias = saved.alias
    }
  }

  function parseTargets(text: string): string[] {
    return text
      .split(/[\s,，;；]+/)
      .map((item) => item.trim())
      .filter(Boolean)
  }

  function validate(): Record<string, string> {
    const errors: Record<string, string> = {}
    if (!form.name.trim()) errors.name = '请填写任务名称'
    if (!form.nodeId) errors.nodeId = '请选择采集节点'
    const targets = parseTargets(form.targetsText)
    if (!targets.length) errors.targets = '请填写目标'
    else if (targets.length > 500) errors.targets = '最多 500 个目标'
    if (!form.credentialAlias) errors.credentialAlias = '请选择凭据'
    if (form.method === 'ssh') {
      if (form.jumpHosts.length > 8) errors.jumpHosts = '最多 8 级跳板机'
      else if (form.jumpHosts.some((jump) => !jump.address.trim() || !jump.credentialAlias)) {
        errors.jumpHosts = '请填写跳板机地址与凭据'
      }
    }
    if (!form.items.length) errors.items = '请选择采集项'
    if (![7, 14, 30].includes(form.perfDays)) errors.perfDays = '请选择性能周期'
    if (!form.concurrency || form.concurrency < 1 || form.concurrency > 200) errors.concurrency = '并发范围为 1 ~ 200'
    return errors
  }

  async function submit() {
    if (creating.value || !props.projectId) return
    const errors = validate()
    fieldErrors.value = errors
    if (Object.keys(errors).length) return

    const payload: CollectTaskPayload = {
      name: form.name.trim(),
      nodeId: form.nodeId,
      method: form.method,
      targets: parseTargets(form.targetsText),
      credentialAlias: form.credentialAlias,
      jumpHosts:
        form.method === 'ssh'
          ? form.jumpHosts.map((jump) => ({
              address: jump.address.trim(),
              credentialAlias: jump.credentialAlias
            }))
          : [],
      items: [...form.items],
      perfDays: form.perfDays,
      concurrency: form.concurrency
    }

    creating.value = true
    try {
      const created = await taskApi.create(props.projectId, payload)
      ElMessage.success('任务已创建')
      visible.value = false
      emit('created', created)
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '创建任务失败')
    } finally {
      creating.value = false
    }
  }
</script>

<style scoped lang="scss">
  .field-row {
    display: flex;
    gap: 8px;
    align-items: center;
    width: 100%;
  }

  .field-grow {
    flex: 1;
  }

  .jump-list {
    width: 100%;
  }

  .jump-row {
    display: flex;
    gap: 8px;
    align-items: center;
    margin-bottom: 8px;

    .el-input {
      flex: 1;
    }
  }

  .jump-credential {
    width: 160px;
  }
</style>
