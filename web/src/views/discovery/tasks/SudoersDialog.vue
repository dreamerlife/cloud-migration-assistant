<!-- sudoers 片段弹窗（T3-08、T3-10）：查看、复制与下载只读 sudoers 配置 · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog v-model="visible" title="sudoers 片段" width="720px" :close-on-click-modal="false">
    <div v-loading="loading" class="sudoers-body">
      <el-empty v-if="loadError" description="加载失败">
        <el-button type="primary" @click="load">重试</el-button>
      </el-empty>
      <el-input v-else :model-value="content" type="textarea" :rows="14" readonly class="sudoers-content" />
    </div>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button :disabled="!content" @click="copy">复制</el-button>
      <el-button type="primary" :disabled="!content" @click="download">下载</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { hostApi } from '@/api/hosts'
  import { saveText } from '@/utils/download'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  const content = ref('')
  const loading = ref(false)
  const loadError = ref(false)

  async function load() {
    if (!props.projectId) {
      content.value = ''
      return
    }
    loading.value = true
    loadError.value = false
    try {
      content.value = await hostApi.sudoers(props.projectId)
    } catch {
      loadError.value = true
      content.value = ''
    } finally {
      loading.value = false
    }
  }

  watch(
    () => props.modelValue,
    (open) => {
      if (!open) {
        content.value = ''
        loadError.value = false
        return
      }
      void load()
    },
    { immediate: true }
  )

  async function copy() {
    if (!content.value) return
    if (!navigator.clipboard) {
      ElMessage.error('复制失败')
      return
    }
    try {
      await navigator.clipboard.writeText(content.value)
      ElMessage.success('已复制')
    } catch {
      ElMessage.error('复制失败')
    }
  }

  function download() {
    if (!content.value) return
    saveText(content.value, 'cma-readonly.sudoers')
  }
</script>

<style scoped lang="scss">
  .sudoers-body {
    min-height: 160px;
  }

  .sudoers-content :deep(textarea) {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12px;
  }
</style>
