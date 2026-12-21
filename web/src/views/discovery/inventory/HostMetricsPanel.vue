<!-- 主机性能曲线面板：7/14/30 天周期、统计值与缺失时段标灰 · @spec QDS-FE v1.1.0 -->
<template>
  <div v-loading="loading" class="metrics-panel">
    <div class="metrics-toolbar">
      <el-radio-group v-model="days" size="small">
        <el-radio-button :value="7">7 天</el-radio-button>
        <el-radio-button :value="14">14 天</el-radio-button>
        <el-radio-button :value="30">30 天</el-radio-button>
      </el-radio-group>
    </div>

    <el-empty v-if="error" description="加载失败">
      <el-button type="primary" @click="load">重试</el-button>
    </el-empty>
    <el-empty v-else-if="!loading && data && !hasAnyData" description="暂无数据" />
    <div v-else-if="data" class="metrics-grid">
      <section v-for="chart in CHARTS" :key="chart.key" class="metric-card">
        <div class="metric-card__head">
          <span class="metric-card__title">{{ chart.title }}</span>
        </div>
        <div class="metric-card__stats">
          <span v-for="line in chart.lines" :key="line.metric" class="metric-card__stat">
            {{ line.name }} {{ statText(line.metric, chart.unit) }}
          </span>
        </div>
        <HostMetricsChart
          :unit="chart.unit"
          :lines="chart.lines"
          :points-by-metric="pointsByMetric"
          :gaps="gaps"
        />
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import {
    hostApi,
    type HostMetricGap,
    type HostMetricPoint,
    type HostMetricStat,
    type HostMetricsResponse
  } from '@/api/hosts'
  import HostMetricsChart from './HostMetricsChart.vue'
  import { formatMetricValue, type MetricChartLine, type MetricUnit } from './hostMetrics'

  interface ChartConfig {
    key: string
    title: string
    unit: MetricUnit
    lines: MetricChartLine[]
  }

  const CHARTS: ChartConfig[] = [
    {
      key: 'cpu',
      title: 'CPU (%)',
      unit: 'percent',
      lines: [{ name: 'CPU', metric: 'cpu', colorVar: '--theme-color' }]
    },
    {
      key: 'mem',
      title: '内存 (%)',
      unit: 'percent',
      lines: [{ name: '内存', metric: 'mem', colorVar: '--el-color-success' }]
    },
    {
      key: 'disk_used',
      title: '磁盘使用率 (%)',
      unit: 'percent',
      lines: [{ name: '使用率', metric: 'disk_used', colorVar: '--el-color-warning' }]
    },
    {
      key: 'disk_iops',
      title: '磁盘 IOPS',
      unit: 'iops',
      lines: [
        { name: '读', metric: 'disk_iops_r', colorVar: '--theme-color' },
        { name: '写', metric: 'disk_iops_w', colorVar: '--el-color-warning' }
      ]
    },
    {
      key: 'disk_bps',
      title: '磁盘吞吐',
      unit: 'bps',
      lines: [
        { name: '读', metric: 'disk_bps_r', colorVar: '--theme-color' },
        { name: '写', metric: 'disk_bps_w', colorVar: '--el-color-warning' }
      ]
    },
    {
      key: 'net',
      title: '网络吞吐',
      unit: 'bps',
      lines: [
        { name: '接收', metric: 'net_rx', colorVar: '--theme-color' },
        { name: '发送', metric: 'net_tx', colorVar: '--el-color-success' }
      ]
    }
  ]

  const props = defineProps<{
    projectId: string | null
    hostId: string
  }>()

  const days = ref<7 | 14 | 30>(14)
  const loading = ref(false)
  const error = ref(false)
  const data = ref<HostMetricsResponse | null>(null)

  const pointsByMetric = computed<Record<string, HostMetricPoint[]>>(() => {
    const out: Record<string, HostMetricPoint[]> = {}
    for (const series of data.value?.series ?? []) {
      if (series.metric) out[series.metric] = series.points ?? []
    }
    return out
  })

  const statsByMetric = computed<Record<string, HostMetricStat>>(() => {
    const out: Record<string, HostMetricStat> = {}
    for (const stat of data.value?.stats ?? []) {
      if (stat.metric) out[stat.metric] = stat
    }
    return out
  })

  const gaps = computed<HostMetricGap[]>(() => data.value?.gaps ?? [])

  const hasAnyData = computed(() =>
    CHARTS.some((chart) => chart.lines.some((line) => (pointsByMetric.value[line.metric]?.length ?? 0) > 0))
  )

  function statText(metric: string, unit: MetricUnit): string {
    const stat = statsByMetric.value[metric]
    if (!stat || stat.avg == null || stat.p95 == null || stat.peak == null) {
      return '均值 — · P95 — · 峰值 —'
    }
    return `均值 ${formatMetricValue(stat.avg, unit)} · P95 ${formatMetricValue(stat.p95, unit)} · 峰值 ${formatMetricValue(stat.peak, unit)}`
  }

  async function load() {
    if (!props.projectId || !props.hostId) {
      data.value = null
      return
    }
    loading.value = true
    error.value = false
    try {
      data.value = await hostApi.metrics(props.projectId, props.hostId, { days: days.value })
    } catch {
      error.value = true
      data.value = null
    } finally {
      loading.value = false
    }
  }

  watch(
    [() => props.projectId, () => props.hostId, days],
    () => void load(),
    { immediate: true }
  )
</script>

<style scoped lang="scss">
  .metrics-panel {
    min-height: 200px;
  }

  .metrics-toolbar {
    display: flex;
    justify-content: flex-end;
    margin-bottom: 12px;
  }

  .metrics-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  .metric-card {
    min-width: 0;
    padding: 12px;
    border: 1px solid var(--art-card-border);
    border-radius: calc(var(--custom-radius) / 2 + 2px);
    background: var(--default-box-color);
  }

  .metric-card__head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 4px;
  }

  .metric-card__title {
    font-size: 14px;
    font-weight: 500;
    color: var(--art-gray-900);
  }

  .metric-card__stats {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 12px;
    min-height: 18px;
    margin-bottom: 4px;
    font-size: 12px;
    color: var(--art-gray-600);
  }

  .metric-card__stat {
    white-space: nowrap;
  }

  @media (max-width: 1100px) {
    .metrics-grid {
      grid-template-columns: minmax(0, 1fr);
    }
  }
</style>
