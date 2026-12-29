<!-- 登录 · T1-11 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="login-page">
    <el-card shadow="never" class="login-card">
      <h3 class="login-title">云迁移助手</h3>
      <el-alert v-if="errorMessage" :title="errorMessage" type="error" show-icon :closable="false" class="mb-3" />
      <el-form :model="form" label-position="top" @submit.prevent="submit">
        <el-form-item label="邮箱" :error="fieldErrors.email">
          <el-input v-model="form.email" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码" :error="fieldErrors.password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="current-password"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-form-item v-if="needTenant" label="租户标识" :error="fieldErrors.tenantId">
          <el-input v-model="form.tenantId" @keyup.enter="submit" />
        </el-form-item>
        <el-button type="primary" class="w-full" :loading="loading" @click="submit">登录</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<script setup lang="ts">
  import { reactive, ref } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { authApi } from '@/api/auth'
  import { extractFieldErrors } from '@/api/error'
  import { useSession } from '@/stores/session'
  import { loadSession } from '@/stores/bootstrap'
  import { landingPath } from '@/router/landing'

  const session = useSession()
  const route = useRoute()
  const router = useRouter()

  const form = reactive({ email: '', password: '', tenantId: '' })
  const loading = ref(false)
  const errorMessage = ref('')
  const fieldErrors = ref<Record<string, string>>({})
  /** 邮箱存在于多个租户时由后端 40001 的字段错误触发 */
  const needTenant = ref(false)

  function target(): string {
    const redirect = route.query.redirect
    if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//')) return redirect
    return landingPath(session.adminLevel)
  }

  async function submit() {
    if (loading.value) return
    loading.value = true
    errorMessage.value = ''
    fieldErrors.value = {}
    try {
      const result = await authApi.login({
        email: form.email.trim(),
        password: form.password,
        tenantId: needTenant.value ? form.tenantId.trim() : undefined
      })
      session.applyTokens(result)
      await loadSession()
      await router.replace(target())
    } catch (error) {
      errorMessage.value = error instanceof Error ? error.message : '登录失败'
      fieldErrors.value = extractFieldErrors(error)
      if (fieldErrors.value.tenantId) needTenant.value = true
    } finally {
      loading.value = false
    }
  }
</script>

<style scoped lang="scss">
  .login-page {
    display: flex;
    align-items: center;
    justify-content: center;
    min-height: 100vh;
    background: var(--default-bg-color);
  }

  .login-card {
    width: 380px;
  }

  .login-title {
    margin: 0 0 16px;
    font-size: 18px;
    font-weight: 600;
    color: var(--art-gray-900);
  }
</style>
