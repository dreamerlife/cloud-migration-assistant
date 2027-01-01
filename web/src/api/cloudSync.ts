import regions from '@/data/cloud-regions.json'
import { http } from './http'
import type { components } from './generated/schema'

/** 云 API 同步接口（T3-04 ~ T3-07）；类型来自 docs/api/openapi.json 生成合同 */
export type CloudSyncTriggerPayload = components['schemas']['TriggerRequest']
export type CloudResource = components['schemas']['CloudResourceResponse']
export type CloudSupplement = components['schemas']['CloudSupplementResponse']
export type CloudProvider = 'aliyun' | 'huawei' | 'tencent' | 'ctyun'

export const CLOUD_PROVIDER_OPTIONS: { value: CloudProvider; label: string }[] = [
  { value: 'aliyun', label: '阿里云' },
  { value: 'huawei', label: '华为云' },
  { value: 'tencent', label: '腾讯云' },
  { value: 'ctyun', label: '天翼云' }
]

export const CLOUD_PROVIDER_LABEL: Record<string, string> = Object.fromEntries(
  CLOUD_PROVIDER_OPTIONS.map((item) => [item.value, item.label])
)

// 审计与 CSV 在构建时读取同一份目录。旧地域只用于展示，不加入新任务的候选列表。
const displayOnly: Partial<Record<CloudProvider, Record<string, string>>> = regions.displayOnly
export const CLOUD_REGION_OPTIONS = Object.fromEntries(
  CLOUD_PROVIDER_OPTIONS.map(({ value: provider }) => [
    provider, Object.entries(regions[provider]).map(([value, label]) => ({ value, label }))
  ])
) as Record<CloudProvider, { value: string; label: string }[]>

export function cloudRegionLabel(provider?: string, region?: string): string {
  const raw = region?.trim() ?? ''
  if (!raw) return '—'
  if (!provider || !Object.hasOwn(CLOUD_PROVIDER_LABEL, provider)) return raw
  const key = provider as CloudProvider
  const code = key === 'aliyun' ? raw.replace(/^oss-/, '') : raw
  const names: Record<string, string> = regions[key]
  if (Object.hasOwn(names, code)) return names[code]
  const extra = displayOnly[key]
  return extra && Object.hasOwn(extra, code) ? extra[code] : raw
}

export function cloudTargetLabel(target: string): string {
  const separator = target.indexOf(':')
  const provider = target.slice(0, separator)
  if (separator < 1 || !Object.hasOwn(CLOUD_PROVIDER_LABEL, provider)) return target
  return CLOUD_PROVIDER_LABEL[provider] + ' · ' + cloudRegionLabel(provider, target.slice(separator + 1))
}

export function matchesRegion(label: string, code: string, query: string): boolean {
  return (label + ' ' + code).toLowerCase().includes(query.trim().toLowerCase())
}

export const CLOUD_SUPPLEMENT_FALLBACK_LABEL: Record<string, string> = {
  host_collect: '主机内采集',
  customer_import: '客户导入',
  monitor_api: '云监控 API',
  none: '无'
}

export const CLOUD_SUPPLEMENT_FALLBACK_TAG: Record<
  string,
  'primary' | 'success' | 'info' | 'warning' | 'danger'
> = {
  host_collect: 'warning',
  customer_import: 'primary',
  monitor_api: 'success',
  none: 'info'
}

export const cloudSyncApi = {
  trigger: (projectId: string, payload: CloudSyncTriggerPayload) =>
    http.post<components['schemas']['TaskResponse']>(`/projects/${projectId}/cloud-sync`, payload),
  listResources: (projectId: string, params: { provider?: string; resourceKind?: string } = {}) =>
    http.get<CloudResource[]>(`/projects/${projectId}/cloud-resources`, { params }),
  listSupplements: (projectId: string, provider?: string) =>
    http.get<CloudSupplement[]>(`/projects/${projectId}/cloud-supplements`, {
      params: provider ? { provider } : {}
    })
}
