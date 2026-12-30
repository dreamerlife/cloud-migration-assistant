<template>
  <el-select
    :model-value="modelValue"
    multiple
    collapse-tags
    collapse-tags-tooltip
    :max-collapse-tags="2"
    :disabled="disabled"
    placeholder="选择项目角色"
    aria-label="项目角色"
    @update:model-value="change"
  >
    <el-option
      v-for="role in ROLES"
      :key="role"
      :label="ROLE_NAME[role]"
      :value="role"
      :disabled="role !== 'CUSTOMER' && serviceEligible === false"
    />
  </el-select>
</template>

<script setup lang="ts">
  import { ROLES, ROLE_NAME, type Role } from '@/types/role'

  const props = defineProps<{ modelValue: Role[]; disabled?: boolean; serviceEligible: boolean }>()
  const emit = defineEmits<{ 'update:modelValue': [value: Role[]] }>()

  function change(next: Role[]) {
    if (props.disabled) return
    // 切换到客户时清空服务方选择，选回服务方时移除客户。
    const customer = next.includes('CUSTOMER') && !props.modelValue.includes('CUSTOMER')
    const selected = customer ? ['CUSTOMER'] : next.filter(role => role !== 'CUSTOMER' && props.serviceEligible)
    emit('update:modelValue', ROLES.filter(role => selected.includes(role)))
  }
</script>
