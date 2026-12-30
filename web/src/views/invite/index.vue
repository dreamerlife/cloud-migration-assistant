<!-- 受邀成员设置密码（T1-11，需求 PJ-03）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="invite-page">
    <el-card shadow="never" class="invite-card">
      <h3 class="invite-title">设置密码</h3>
      <el-alert v-if="errorMessage" :title="errorMessage" type="error" show-icon :closable="false" class="mb-3" />
      <el-form :model="form" label-position="top" @submit.prevent="submit">
        <el-form-item label="密码" :error="fieldErrors.password">
          <el-input v-model="form.password" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="确认密码" :error="confirmError">
          <el-input
            v-model="form.confirm"
            type="password"
            show-password
            autocomplete="new-password"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button type="primary" class="w-full" :loading="loading" @click="submit">设置密码并登录</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<script setup lang="ts">
  import { computed, reactive, ref } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { authApi } from '@/api/auth'
  import { extractFieldErrors } from '@/api/error'
  import { useSession } from '@/stores/session'
  import { loadSession } from '@/stores/bootstrap'
  import { landingPath } from '@/router/landing'

  const MIN_PASSWORD_LENGTH = 8

  const session = useSession()
  const route = useRoute()
  const router = useRouter()

  const form = reactive({ password: '', confirm: '' })
  const loading = ref(false)
  const errorMessage = ref('')
  const fieldErrors = ref<Record<string, string>>({})

  const confirmError = computed(() =>
    form.confirm && form.confirm !== form.password ? '两次输入的密码不一致' : ''
  )

  async function submit() {
    if (loading.value) return
    errorMessage.value = ''
    fieldErrors.value = {}
    if (form.password.length < MIN_PASSWORD_LENGTH) {
      fieldErrors.value = { password: `长度不能少于 ${MIN_PASSWORD_LENGTH} 位` }
      return
    }
    if (form.password !== form.confirm) return
    loading.value = true
    try {
      const token = String(route.params.token ?? '')
      const result = await authApi.acceptInvitation(token, form.password)
      session.applyTokens(result)
      await loadSession()
      await router.replace(landingPath(session.adminLevel, session.can('WORKBENCH')))
    } catch (error) {
      errorMessage.value = error instanceof Error ? error.message : '设置密码失败'
      fieldErrors.value = extractFieldErrors(error)
    } finally {
      loading.value = false
    }
  }
</script>

<style scoped lang="scss">
  .invite-page {
    display: flex;
    align-items: center;
    justify-content: center;
    min-height: 100vh;
    background: var(--default-bg-color);
  }

  .invite-card {
    width: 380px;
  }

  .invite-title {
    margin: 0 0 16px;
    font-size: 18px;
    font-weight: 600;
    color: var(--art-gray-900);
  }
</style>
