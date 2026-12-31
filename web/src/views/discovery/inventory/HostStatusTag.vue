<template>
  <span v-if="kind === 'power' && power === 'none'">—</span>
  <el-tag v-else-if="kind === 'power'" size="small" :type="powerType[power]">
    {{ HOST_POWER_STATUS_LABEL[power] }}
  </el-tag>
  <el-tag v-else size="small" :type="agentType[agent]">
    {{ HOST_AGENT_STATUS_LABEL[agent] }}
  </el-tag>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import {
    HOST_AGENT_STATUS_LABEL,
    HOST_POWER_STATUS_LABEL,
    hostAgentState,
    type HostAgentState,
    type HostPowerStatus,
    type HostSummary
  } from '@/api/hosts'

  const props = defineProps<{ host: HostSummary; kind: 'power' | 'agent' }>()
  const power = computed(() => props.host.powerStatus ?? 'none')
  const agent = computed(() => hostAgentState(props.host))
  const powerType = {
    running: 'success', stopped: 'info', starting: 'primary', stopping: 'warning', restarting: 'primary',
    creating: 'primary', error: 'danger', unknown: 'info', none: 'info'
  } as const satisfies Record<HostPowerStatus, string>
  const agentType = {
    installed: 'success', stopped: 'warning', uninstalled: 'info', none: 'info'
  } as const satisfies Record<HostAgentState, string>
</script>
