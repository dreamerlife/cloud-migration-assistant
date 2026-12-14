<!-- 资源清单 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">资源清单</h3>
        <div>
          <el-button v-perm="'TASK'" type="primary">导入清单</el-button>
        </div>
      </div>
      <el-empty description="暂无数据" />
    </el-card>
  </div>
</template>
