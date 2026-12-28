<template>
  <el-dialog :model-value="true" title="Agent 控制" width="min(480px, 94vw)" @close="emit('close')">
    <el-descriptions :column="1" border>
      <el-descriptions-item label="主机">{{ host.hostname || '—' }} · {{ host.ip }}</el-descriptions-item>
      <el-descriptions-item v-if="result" label="最近指令">
        {{ result.action === 'stop' ? '停止采集' : '卸载 Agent' }}
        <el-tag :type="tag">{{ status }}</el-tag>
      </el-descriptions-item>
      <el-descriptions-item v-if="result?.issuedAt" label="下发时间">
        {{ dayjs(result.issuedAt).format('YYYY-MM-DD HH:mm:ss') }}
      </el-descriptions-item>
      <el-descriptions-item v-if="result?.error" label="失败原因">{{ result.error }}</el-descriptions-item>
    </el-descriptions>
    <el-button v-if="lookupFailed" link type="primary" @click="refresh">状态查询失败，重试</el-button>
    <template #footer>
      <el-button @click="emit('close')">关闭</el-button>
      <el-button :disabled="disabled" @click="issue('stop')">停止采集</el-button>
      <el-button type="danger" :disabled="disabled" @click="issue('uninstall')">卸载 Agent</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, onBeforeUnmount, ref } from 'vue'
  import dayjs from 'dayjs'
  import { ElMessageBox } from 'element-plus/es/components/message-box/index'
  import { agentApi, type ControlAction, type ControlResult } from '@/api/agents'
  import type { HostSummary } from '@/api/hosts'
  import { useSession } from '@/stores/session'

  const { host } = defineProps<{ host: HostSummary }>()
  const emit = defineEmits<{ close: [] }>()
  const session = useSession()
  const key = `agent-control:${session.userId}:${host.projectId}:${host.id}`
  const result = ref<ControlResult>()
  const busy = ref(false)
  const lookupFailed = ref(false)
  const disabled = computed(() => busy.value || result.value?.status === 'issued' || !session.can('TASK'))
  const labels: Record<string, string> = {
    issued: '已下发，等待确认', completed: '执行成功', failed: '执行失败', expired: '已过期，未确认'
  }
  const status = computed(() => labels[result.value?.status ?? ''] ?? '状态未知')
  const tag = computed(() => result.value?.status === 'completed' ? 'success' :
    result.value?.status === 'failed' ? 'danger' : 'warning')
  let controlId = sessionStorage.getItem(key)
  let timer: ReturnType<typeof setTimeout> | undefined
  let closed = false
  // 2 秒一次，覆盖 120 秒指令有效期并留出回执延迟。
  let checks = 0
  onBeforeUnmount(() => {
    closed = true
    clearTimeout(timer)
  })

  async function refresh() {
    if (!controlId || closed || busy.value) return
    busy.value = true
    lookupFailed.value = false
    try {
      result.value = await agentApi.controlStatus(host.projectId, controlId)
      if (!closed && result.value.status === 'issued') {
        if (++checks <= 65) timer = setTimeout(refresh, 2000)
        else lookupFailed.value = true
      }
    } catch {
      lookupFailed.value = true
    } finally {
      busy.value = false
    }
  }

  async function issue(action: ControlAction) {
    if (disabled.value || !host.ip) return
    const title = action === 'stop' ? '停止采集' : '卸载 Agent'
    const message = action === 'stop'
      ? `确认停止 ${host.ip} 上的 Agent？停止后需在主机上重新启动才能接收远程指令。`
      : `确认卸载 ${host.ip} 上的 Agent 并清理服务和凭据？`
    const confirmed = await ElMessageBox.confirm(message, title, {
      type: 'warning', confirmButtonText: title, cancelButtonText: '取消'
    }).then(() => true, () => false)
    if (!confirmed || closed || disabled.value || host.projectId !== session.projectId) return
    busy.value = true
    try {
      result.value = await agentApi.control(host.projectId, host.id, action)
      controlId = result.value.controlId ?? null
      if (controlId) sessionStorage.setItem(key, controlId)
      checks = 0
    } catch {
      // 统一请求层显示下发错误。
      return
    } finally {
      busy.value = false
    }
    await refresh()
  }

  if (controlId) void refresh()
</script>
