<!-- 采集任务 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">采集任务</h3>
      </div>

      <el-tabs v-model="tab">
        <el-tab-pane label="采集任务" name="tasks">
          <TasksPanel @open-import="openImport" />
        </el-tab-pane>
        <!-- 采集节点（T1-12）：切到该页签才建立实时推送连接 -->
        <el-tab-pane label="采集节点" name="nodes">
          <NodesPanel v-if="tab === 'nodes'" />
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup lang="ts">
  import { ref } from 'vue'
  import { useRouter } from 'vue-router'
  import NodesPanel from '../nodes/NodesPanel.vue'
  import TasksPanel from './TasksPanel.vue'

  const router = useRouter()
  const tab = ref('tasks')

  function openImport() {
    void router.push({ name: 'discovery-inventory', query: { import: '1' } })
  }
</script>
