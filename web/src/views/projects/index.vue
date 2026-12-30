<!-- 项目列表与创建（T1-11，需求 PJ-01）· @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">项目列表</h3>
        <el-button v-if="!session.customerAccount && session.adminLevel !== 'PLATFORM_ADMIN'" type="primary" @click="openCreate">新建项目</el-button>
      </div>

      <el-table v-loading="loading" :data="session.projects" @row-click="enter">
        <el-table-column prop="name" label="项目名称" min-width="180" />
        <el-table-column prop="customer" label="客户" min-width="140" />
        <el-table-column label="目标云" min-width="180">
          <template #default="{ row }">
            {{ (row.clouds ?? []).map((code: string) => CLOUD_NAME[code] ?? code).join('、') }}
          </template>
        </el-table-column>
        <el-table-column label="起止日期" min-width="200">
          <template #default="{ row }">{{ row.startDate }} ~ {{ row.endDate }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 'archived' ? 'warning' : 'success'" size="small">
              {{ row.status === 'archived' ? '已归档' : '进行中' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="我的角色" width="120">
          <template #default="{ row }">{{ row.role ? ROLE_NAME[row.role as Role] : '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="right">
          <template #default="{ row }">
            <el-button link type="primary" @click.stop="enter(row)">进入</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无项目" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="createVisible" title="新建项目" width="520px">
      <el-form :model="form" label-width="96px">
        <el-form-item label="项目名称" :error="fieldErrors.name">
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="客户名称" :error="fieldErrors.customer">
          <el-input v-model="form.customer" maxlength="128" />
        </el-form-item>
        <el-form-item label="目标云" :error="fieldErrors.clouds">
          <el-select v-model="form.clouds" multiple class="w-full">
            <el-option v-for="cloud in CLOUDS" :key="cloud.code" :label="cloud.label" :value="cloud.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="开始日期" :error="fieldErrors.startDate">
          <el-date-picker v-model="form.startDate" type="date" value-format="YYYY-MM-DD" class="w-full" />
        </el-form-item>
        <el-form-item label="结束日期" :error="fieldErrors.endDate">
          <el-date-picker v-model="form.endDate" type="date" value-format="YYYY-MM-DD" class="w-full" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="!canSubmit" @click="create">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, reactive, ref } from 'vue'
  import { useRouter } from 'vue-router'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { projectApi, type Project, type ProjectPayload } from '@/api/projects'
  import { extractFieldErrors } from '@/api/error'
  import { useSession } from '@/stores/session'
  import { CLOUDS, CLOUD_NAME, ROLE_NAME, type Role } from '@/types/role'

  const session = useSession()
  const router = useRouter()

  const loading = ref(false)
  const saving = ref(false)
  const createVisible = ref(false)
  const fieldErrors = ref<Record<string, string>>({})
  const form = reactive<ProjectPayload>({ name: '', customer: '', clouds: [], startDate: '', endDate: '' })

  const canSubmit = computed(
    () =>
      !!form.name.trim() &&
      !!form.customer.trim() &&
      form.clouds.length > 0 &&
      !!form.startDate &&
      !!form.endDate &&
      form.endDate >= form.startDate
  )

  async function reload() {
    loading.value = true
    try {
      session.setProjects(await projectApi.list())
    } finally {
      loading.value = false
    }
  }

  onMounted(reload)

  function enter(project: Project) {
    if (!session.selectProject(project.id)) return
    router.push('/')
  }

  function openCreate() {
    form.name = ''
    form.customer = ''
    form.clouds = []
    form.startDate = ''
    form.endDate = ''
    fieldErrors.value = {}
    createVisible.value = true
  }

  async function create() {
    if (saving.value || !canSubmit.value) return
    saving.value = true
    fieldErrors.value = {}
    try {
      const created = await projectApi.create({
        name: form.name.trim(),
        customer: form.customer.trim(),
        clouds: [...form.clouds],
        startDate: form.startDate,
        endDate: form.endDate
      })
      session.syncProject(created)
      session.selectProject(created.id)
      createVisible.value = false
      ElMessage.success('项目已创建')
      await router.push('/')
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '创建失败')
    } finally {
      saving.value = false
    }
  }
</script>
