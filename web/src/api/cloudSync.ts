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

export const CLOUD_REGION_OPTIONS: Record<CloudProvider, { value: string; label: string }[]> = {
  aliyun: [
    { value: 'cn-hangzhou', label: 'cn-hangzhou 杭州' },
    { value: 'cn-shanghai', label: 'cn-shanghai 上海' },
    { value: 'cn-beijing', label: 'cn-beijing 北京' },
    { value: 'cn-shenzhen', label: 'cn-shenzhen 深圳' },
    { value: 'cn-chengdu', label: 'cn-chengdu 成都' },
    { value: 'cn-hongkong', label: 'cn-hongkong 香港' }
  ],
  huawei: [
    { value: 'cn-north-1', label: 'cn-north-1 北京一' },
    { value: 'cn-north-4', label: 'cn-north-4 北京四' },
    { value: 'cn-east-3', label: 'cn-east-3 上海一' },
    { value: 'cn-south-1', label: 'cn-south-1 广州' },
    { value: 'cn-southwest-2', label: 'cn-southwest-2 贵阳一' }
  ],
  tencent: [
    { value: 'ap-guangzhou', label: 'ap-guangzhou 广州' },
    { value: 'ap-shanghai', label: 'ap-shanghai 上海' },
    { value: 'ap-beijing', label: 'ap-beijing 北京' },
    { value: 'ap-nanjing', label: 'ap-nanjing 南京' },
    { value: 'ap-chengdu', label: 'ap-chengdu 成都' },
    { value: 'ap-hongkong', label: 'ap-hongkong 香港' }
  ],
  ctyun: [
    { value: '200000002401', label: '200000002401 长沙42' },
    { value: '200000001790', label: '200000001790' }
  ]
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
