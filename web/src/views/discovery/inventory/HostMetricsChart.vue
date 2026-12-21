<!-- 单指标性能曲线（ECharts）：缺失时段 markArea 标灰 · @spec QDS-FE v1.1.0 -->
<template>
  <div v-if="hasData" ref="chartRef" class="metrics-chart" />
  <el-empty v-else description="暂无数据" :image-size="48" />
</template>

<script setup lang="ts">
  import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
  import { init as initChart, use as useECharts } from 'echarts/core'
  import { LineChart } from 'echarts/charts'
  import { GridComponent, MarkAreaComponent, TooltipComponent } from 'echarts/components'
  import { CanvasRenderer } from 'echarts/renderers'
  import type { EChartsCoreOption } from 'echarts/core'
  import type { HostMetricGap, HostMetricPoint } from '@/api/hosts'
  import { formatMetricValue, type MetricChartLine, type MetricUnit } from './hostMetrics'

  useECharts([LineChart, GridComponent, TooltipComponent, MarkAreaComponent, CanvasRenderer])

  const props = defineProps<{
    unit: MetricUnit
    lines: MetricChartLine[]
    pointsByMetric: Record<string, HostMetricPoint[]>
    gaps: HostMetricGap[]
  }>()

  const chartRef = ref<HTMLDivElement | null>(null)
  let chart: ReturnType<typeof initChart> | null = null
  let resizeObserver: ResizeObserver | null = null

  const hasData = computed(() =>
    props.lines.some((line) => (props.pointsByMetric[line.metric]?.length ?? 0) > 0)
  )

  function cssVar(name: string, fallback: string): string {
    if (typeof window === 'undefined' || typeof document === 'undefined') return fallback
    const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
    return value || fallback
  }

  function tsValue(value: string | undefined): number | null {
    if (!value) return null
    const ts = new Date(value).getTime()
    return Number.isFinite(ts) ? ts : null
  }

  function buildOption(): EChartsCoreOption {
    const labelColor = cssVar('--art-gray-500', '#949eb7')
    const axisColor = cssVar('--art-gray-300', '#e6eaeb')
    const splitColor = cssVar('--art-gray-200', '#f2f4f5')
    const gapColor = cssVar('--art-gray-300', '#e6eaeb')

    const gapAreas = props.gaps
      .map((gap) => {
        const start = tsValue(gap.startTs)
        const end = tsValue(gap.endTs)
        return start != null && end != null && end > start ? [{ xAxis: start }, { xAxis: end }] : null
      })
      .filter((item): item is [{ xAxis: number }, { xAxis: number }] => item !== null)

    const series: Array<Record<string, unknown>> = props.lines.map((line, index) => {
      const points = props.pointsByMetric[line.metric] ?? []
      const color = cssVar(line.colorVar, '#165dff')
      const data = points
        .map((point) => {
          const ts = tsValue(point.ts)
          return ts == null ? null : [ts, point.avg ?? 0]
        })
        .filter((item): item is [number, number] => item !== null)
      return {
        name: line.name,
        type: 'line',
        showSymbol: false,
        sampling: 'lttb',
        connectNulls: false,
        lineStyle: { width: 1.5, color },
        itemStyle: { color },
        data,
        markArea:
          index === 0 && gapAreas.length
            ? {
                silent: true,
                itemStyle: { color: gapColor, opacity: 0.55 },
                data: gapAreas
              }
            : undefined
      }
    })

    return {
      animation: false,
      grid: { left: 56, right: 16, top: 12, bottom: 28 },
      tooltip: {
        trigger: 'axis',
        confine: true,
        valueFormatter: (value: unknown) => (typeof value === 'number' ? formatMetricValue(value, props.unit) : '—')
      },
      xAxis: {
        type: 'time',
        axisLine: { lineStyle: { color: axisColor } },
        axisLabel: { color: labelColor, fontSize: 11, hideOverlap: true },
        splitLine: { show: false }
      },
      yAxis: {
        type: 'value',
        axisLabel: {
          color: labelColor,
          fontSize: 11,
          formatter: (value: number) => formatMetricValue(value, props.unit)
        },
        splitLine: { lineStyle: { color: splitColor } }
      },
      series
    }
  }

  function renderChart() {
    if (!hasData.value) {
      chart?.dispose()
      chart = null
      return
    }
    void nextTick(() => {
      if (!chartRef.value) return
      if (!chart) chart = initChart(chartRef.value)
      chart.setOption(buildOption(), true)
    })
  }

  function onResize() {
    chart?.resize()
  }

  function observeResize() {
    if (resizeObserver || !chartRef.value || typeof ResizeObserver === 'undefined') return
    resizeObserver = new ResizeObserver(onResize)
    resizeObserver.observe(chartRef.value)
  }

  onMounted(() => {
    window.addEventListener('resize', onResize)
    observeResize()
    renderChart()
  })

  onBeforeUnmount(() => {
    window.removeEventListener('resize', onResize)
    resizeObserver?.disconnect()
    resizeObserver = null
    chart?.dispose()
    chart = null
  })

  watch(
    () => [props.lines, props.pointsByMetric, props.gaps, props.unit],
    () => renderChart(),
    { deep: true }
  )
</script>

<style scoped lang="scss">
  .metrics-chart {
    width: 100%;
    height: 200px;
    min-width: 0;
  }
</style>
