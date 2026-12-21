export interface MetricChartLine {
  name: string
  metric: string
  colorVar: string
}

export type MetricUnit = 'percent' | 'iops' | 'bps'

export function formatMetricValue(value: number, unit: MetricUnit): string {
  if (!Number.isFinite(value)) return '—'
  if (unit === 'percent') return `${Number(value.toFixed(1))}%`
  if (unit === 'iops') return `${Number(value.toFixed(1))} 次/s`
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s', 'TB/s']
  let v = value
  let idx = 0
  while (Math.abs(v) >= 1024 && idx < units.length - 1) {
    v /= 1024
    idx += 1
  }
  return `${Number(v.toFixed(1))} ${units[idx]}`
}
