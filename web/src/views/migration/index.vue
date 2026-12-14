<!-- 数据迁移 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">数据迁移</h3>
        <div>
          <el-button v-perm="'MIGRATION'" type="primary">新建迁移任务</el-button>
        </div>
      </div>
      <el-empty description="暂无数据" />
    </el-card>
  </div>
</template>
