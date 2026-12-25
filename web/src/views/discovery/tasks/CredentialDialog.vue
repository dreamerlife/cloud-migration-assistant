<!-- 录入凭据弹窗（T2-10）：凭据明文只提交到请求，不落前端存储 · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog v-model="visible" title="录入凭据" width="520px" :close-on-click-modal="false" @closed="clearSensitive">
    <el-form :model="form" label-width="96px">
      <el-form-item label="凭据别名" :error="fieldErrors.alias">
        <el-input v-model="form.alias" maxlength="64" placeholder="prod-ssh" autocomplete="off" />
      </el-form-item>
      <el-form-item :label="usernameLabel" :error="fieldErrors.username">
        <el-input v-model="form.username" maxlength="128" :placeholder="usernamePlaceholder" autocomplete="off" />
      </el-form-item>
      <el-form-item v-if="method === 'ssh'" label="类型" :error="fieldErrors.type">
        <el-radio-group v-model="form.type" :disabled="method !== 'ssh'">
          <el-radio-button v-for="option in typeOptions" :key="option.value" :value="option.value">
            {{ option.label }}
          </el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.type === 'ssh_key'" label="私钥" :error="fieldErrors.secret">
        <el-input v-model="form.secret" type="textarea" :rows="4" autocomplete="off" />
      </el-form-item>
      <el-form-item v-else :label="secretLabel" :error="fieldErrors.secret">
        <el-input
          v-model="form.secret"
          type="password"
          show-password
          autocomplete="new-password"
          maxlength="16384"
        />
      </el-form-item>
      <el-form-item v-if="form.type === 'ssh_key'" label="私钥口令" :error="fieldErrors.passphrase">
        <el-input
          v-model="form.passphrase"
          type="password"
          show-password
          autocomplete="new-password"
          maxlength="256"
        />
      </el-form-item>
      <el-form-item label="完成后删除">
        <el-tooltip :disabled="!sampling" content="持续采样需使用保留凭据" placement="top">
          <el-switch v-model="form.autoDelete" :disabled="sampling" />
        </el-tooltip>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import {
    credentialApi,
    type CredentialInfo,
    type CredentialMethod,
    type CredentialType
  } from '@/api/credentials'
  import { extractFieldErrors } from '@/api/error'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
    nodeId: string
    method: CredentialMethod
    sampling?: boolean
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'saved', credential: CredentialInfo): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const form = reactive({
    alias: '',
    username: '',
    type: 'ssh_password' as CredentialType,
    secret: '',
    passphrase: '',
    autoDelete: false
  })
  const fieldErrors = ref<Record<string, string>>({})
  const saving = ref(false)

  const usernameLabel = computed(() => (props.method === 'cloud_api' ? 'AccessKey' : '用户名'))
  const usernamePlaceholder = computed(() => (props.method === 'cloud_api' ? 'AccessKey' : 'readonly'))
  const secretLabel = computed(() => (props.method === 'cloud_api' ? 'SecretKey' : '密码'))

  const typeOptions = computed<{ value: CredentialType; label: string }[]>(() => {
    if (props.method === 'cloud_api') return [{ value: 'cloud_ak_sk', label: 'AccessKey' }]
    if (props.method === 'winrm') return [{ value: 'winrm_password', label: '密码' }]
    return [
      { value: 'ssh_password', label: '密码' },
      { value: 'ssh_key', label: '私钥' }
    ]
  })

  function defaultType(): CredentialType {
    if (props.method === 'cloud_api') return 'cloud_ak_sk'
    return props.method === 'winrm' ? 'winrm_password' : 'ssh_password'
  }

  function resetForm() {
    form.alias = ''
    form.username = ''
    form.type = defaultType()
    form.secret = ''
    form.passphrase = ''
    form.autoDelete = false
    fieldErrors.value = {}
  }

  watch(
    () => props.sampling,
    (value) => {
      if (value) form.autoDelete = false
    }
  )

  function clearSensitive() {
    form.username = ''
    form.secret = ''
    form.passphrase = ''
  }

  watch(
    () => props.modelValue,
    (open) => {
      if (open) resetForm()
      else clearSensitive()
    },
    { immediate: true }
  )

  function validate(): Record<string, string> {
    const errors: Record<string, string> = {}
    if (!props.nodeId) errors.nodeId = '请先选择采集节点'
    if (!form.alias.trim()) errors.alias = '请填写凭据别名'
    if (!form.username.trim()) errors.username = props.method === 'cloud_api' ? '请填写 AccessKey' : '请填写用户名'
    if (!form.secret) errors.secret = props.method === 'cloud_api' ? '请填写 SecretKey' : '请填写密码'
    if (form.type === 'ssh_key' && !form.secret.trim()) errors.secret = '请填写私钥'
    if (props.method === 'winrm' && form.type !== 'winrm_password') errors.type = '请选择 WinRM 密码'
    if (props.method === 'cloud_api' && form.type !== 'cloud_ak_sk') errors.type = '请选择 AccessKey 类型'
    if (props.method === 'ssh' && form.type !== 'ssh_password' && form.type !== 'ssh_key') {
      errors.type = '请选择 SSH 凭据类型'
    }
    return errors
  }

  async function submit() {
    if (saving.value || !props.projectId) return
    const errors = validate()
    fieldErrors.value = errors
    if (Object.keys(errors).length) return

    saving.value = true
    try {
      const saved = await credentialApi.save(props.projectId, {
        alias: form.alias.trim(),
        nodeId: props.nodeId,
        type: form.type,
        username: form.username.trim(),
        secret: form.secret,
        ...(form.type === 'ssh_key' && form.passphrase ? { passphrase: form.passphrase } : {}),
        autoDelete: props.sampling ? false : form.autoDelete
      })
      clearSensitive()
      ElMessage.success('凭据已保存')
      visible.value = false
      emit('saved', saved)
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '保存凭据失败')
    } finally {
      saving.value = false
    }
  }
</script>
