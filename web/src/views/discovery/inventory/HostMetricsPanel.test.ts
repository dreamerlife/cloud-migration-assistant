import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import { ElLoadingDirective } from 'element-plus/es/components/loading/index'
import type { HostMetricsResponse } from '@/api/hosts'

const hostApi = vi.hoisted(() => ({ metrics: vi.fn() }))
const setOption = vi.hoisted(() => vi.fn())
const init = vi.hoisted(() => vi.fn(() => ({ setOption, resize: vi.fn(), dispose: vi.fn() })))

vi.mock('echarts/core', () => ({ init, use: vi.fn() }))

vi.mock('@/api/hosts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/hosts')>()
  return { ...actual, hostApi }
})

import HostMetricsPanel from './HostMetricsPanel.vue'

function makeMetrics(overrides: Partial<HostMetricsResponse> = {}): HostMetricsResponse {
  return {
    hostId: 'h1',
    days: 14,
    from: '2026-12-07T00:00:00Z',
    to: '2026-12-21T00:00:00Z',
    series: [
      {
        metric: 'cpu',
        points: [
          { ts: '2026-12-20T10:00:00Z', avg: 10, max: 12 },
          { ts: '2026-12-20T10:01:00Z', avg: 30, max: 35 }
        ]
      },
      { metric: 'mem', points: [] }
    ],
    stats: [{ metric: 'cpu', windowDays: 14, avg: 20, p95: 28, peak: 35 }],
    gaps: [{ startTs: '2026-12-20T10:02:00Z', endTs: '2026-12-20T12:02:00Z' }],
    ...overrides
  }
}

async function settle() {
  await flushPromises()
  await nextTick()
  await flushPromises()
}

function mountPanel() {
  return mount(HostMetricsPanel, {
    props: { projectId: 'p1', hostId: 'h1' },
    global: { directives: { loading: ElLoadingDirective } }
  })
}

describe('主机性能曲线面板', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    hostApi.metrics.mockResolvedValue(makeMetrics())
  })

  it('加载 14 天曲线、渲染统计值并用 markArea 标灰缺失时段', async () => {
    const wrapper = mountPanel()
    await settle()

    expect(hostApi.metrics).toHaveBeenCalledWith('p1', 'h1', { days: 14 })
    const text = wrapper.text()
    expect(text).toContain('CPU (%)')
    expect(text).toContain('CPU 均值 20% · P95 28% · 峰值 35%')
    expect(text).toContain('内存 (%)')
    expect(text).toContain('磁盘 IOPS')
    expect(text).toContain('磁盘吞吐')
    expect(text).toContain('网络吞吐')
    expect(text).toContain('均值 — · P95 — · 峰值 —')

    expect(init).toHaveBeenCalled()
    expect(setOption).toHaveBeenCalled()
    const option = setOption.mock.calls[0][0] as {
      series: Array<{ data: number[][]; markArea?: { data: Array<Array<{ xAxis: number }>> } }>
    }
    expect(option.series[0].data).toEqual([
      [Date.parse('2026-12-20T10:00:00Z'), 10],
      [Date.parse('2026-12-20T10:01:00Z'), 30]
    ])
    expect(option.series[0].markArea?.data).toEqual([
      [
        { xAxis: Date.parse('2026-12-20T10:02:00Z') },
        { xAxis: Date.parse('2026-12-20T12:02:00Z') }
      ]
    ])
  })

  it('切换 7/30 天周期时重新请求对应窗口数据', async () => {
    const wrapper = mountPanel()
    await settle()

    const radio = wrapper.findComponent({ name: 'ElRadioGroup' })
    radio.vm.$emit('update:modelValue', 7)
    await settle()
    expect(hostApi.metrics).toHaveBeenLastCalledWith('p1', 'h1', { days: 7 })

    radio.vm.$emit('update:modelValue', 30)
    await settle()
    expect(hostApi.metrics).toHaveBeenLastCalledWith('p1', 'h1', { days: 30 })
  })

  it('空数据展示空态，加载失败可重试', async () => {
    hostApi.metrics.mockResolvedValueOnce(
      makeMetrics({ series: [{ metric: 'cpu', points: [] }], stats: [], gaps: [] })
    )
    const empty = mountPanel()
    await settle()
    expect(empty.text()).toContain('暂无数据')

    hostApi.metrics.mockRejectedValueOnce(new Error('boom'))
    const failed = mountPanel()
    await settle()
    expect(failed.text()).toContain('加载失败')

    hostApi.metrics.mockResolvedValueOnce(makeMetrics())
    const retry = failed.findAll('button').find((item) => item.text().includes('重试'))
    await retry!.trigger('click')
    await settle()
    expect(failed.text()).toContain('CPU (%)')
  })
})
