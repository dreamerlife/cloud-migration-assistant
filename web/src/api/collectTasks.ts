import { http } from './http'
import type { components } from './generated/schema'

/** 采集任务接口（T2-07、T2-10）；字段与 docs/api/openapi.json 生成的 TaskResponse 一致 */
export type CollectMethod = 'ssh' | 'winrm' | 'agent' | 'cloud_api'
export type CollectTaskCreateMethod = 'ssh' | 'winrm'
export type CollectTaskStatus = 'pending' | 'running' | 'completed' | 'failed' | 'cancelled' | 'stopped'

export interface CollectTaskJumpHost {
  address: string
  credentialAlias: string
}

export interface CollectTaskOptions {
  credentialAlias: string
  jumpHosts: CollectTaskJumpHost[]
  items: string[]
  perfDays: number
  concurrency: number
  samplingEnabled?: boolean
}

export interface CollectTaskSampling {
  enabled: boolean
  days?: number | null
  startedAt?: string | null
  expiresAt?: string | null
  status?: string | null
  total: number
  pending: number
  running: number
  degraded: number
  stopping: number
  completed: number
  stopped: number
  failed: number
  skipped: number
}

export interface SamplingJob {
  id: string
  taskId: string
  hostId: string
  target: string
  method: string
  status: string
  revision: number
  startedAt: string
  expiresAt: string
  issuedAt: string
  authorizedUntil: string
  lastSampledAt: string | null
  failureCount: number
  failureReason: string | null
  stopReason: string | null
  updatedAt: string
}

export interface SamplingSkip {
  target: string
  reason: string
}

export interface SamplingDetail {
  jobs: { items: SamplingJob[]; total: number; page: number; size: number }
  skips: SamplingSkip[]
}

export interface CollectTaskFailure {
  target: string
  reason: string
  detail: string
}

export interface CollectTask {
  id: string
  projectId: string
  nodeId: string
  name: string
  method: CollectMethod
  targets: string[]
  options: CollectTaskOptions
  status: CollectTaskStatus
  percent: number
  failures: CollectTaskFailure[]
  createdBy: string
  retryOf: string | null
  createdAt: string
  updatedAt: string
  startedAt: string | null
  finishedAt: string | null
  sampling?: CollectTaskSampling | null
}

export interface CollectTaskPage {
  items: CollectTask[]
  total: number
  page: number
  size: number
}

/** 创建采集任务请求体（复用生成的 CreateRequest，收窄 method 与跳板机结构） */
export type CollectTaskPayload = Omit<components['schemas']['CreateRequest'], 'method' | 'jumpHosts'> & {
  method: CollectTaskCreateMethod
  jumpHosts?: CollectTaskJumpHost[]
}

export const TASK_STATUS_LABEL: Record<string, string> = {
  pending: '等待中',
  running: '进行中',
  completed: '已完成',
  failed: '失败',
  cancelled: '已取消',
  stopped: '已停止'
}

export const TASK_STATUS_TAG: Record<string, 'primary' | 'success' | 'info' | 'warning' | 'danger'> = {
  pending: 'info',
  running: 'primary',
  completed: 'success',
  failed: 'danger',
  cancelled: 'info',
  stopped: 'warning'
}

export const FAILURE_REASON_LABEL: Record<string, string> = {
  credential_invalid: '凭据错误',
  network_unreachable: '网络不可达',
  connect_timeout: '连接超时',
  permission_denied: '权限不足',
  winrm_disabled: 'WinRM 未开启',
  os_unsupported: '系统不支持',
  cancelled: '已取消',
  unknown: '未知错误'
}

export const COLLECT_ITEM_OPTIONS: { value: string; label: string }[] = [
  { value: 'system', label: '系统' },
  { value: 'resources', label: '资源' },
  { value: 'network', label: '网络' },
  { value: 'software', label: '软件' },
  { value: 'storage', label: '存储挂载' },
  { value: 'certificates', label: '证书' }
]

export const METHOD_LABEL: Record<string, string> = {
  ssh: 'SSH',
  winrm: 'WinRM',
  agent: 'Agent',
  cloud_api: '云 API'
}

export const COLLECT_ITEM_LABEL: Record<string, string> = {
  ...Object.fromEntries(COLLECT_ITEM_OPTIONS.map((item) => [item.value, item.label])),
  cloud_resources: '云资源',
  metrics: '监控指标',
  agent_install: 'Agent 安装',
  capabilities_probe: '能力探测'
}

export const SAMPLING_STATUS_LABEL: Record<string, string> = {
  pending: '待启动',
  running: '采样中',
  degraded: '采样异常',
  stopping: '停止中',
  completed: '已到期',
  stopped: '已停止',
  failed: '采样失败'
}

export const SAMPLING_STATUS_TAG: Record<string, 'primary' | 'success' | 'info' | 'warning' | 'danger'> = {
  pending: 'info',
  running: 'primary',
  degraded: 'warning',
  stopping: 'warning',
  completed: 'success',
  stopped: 'info',
  failed: 'danger'
}

export const SAMPLING_REASON_LABEL: Record<string, string> = {
  authorization_expired: '授权已过期',
  credential_invalid: '凭据无效',
  credential_version_mismatch: '凭据已变更',
  os_unsupported: '系统不支持',
  network_unreachable: '网络不可达',
  connect_timeout: '连接超时',
  timeout: '采样超时',
  permission_denied: '权限不足',
  winrm_disabled: 'WinRM 未开启',
  no_metrics: '未获取到指标',
  sample_failed: '采样失败',
  capacity_exceeded: '节点容量不足',
  agent_takeover: 'Agent 接管',
  already_sampling: '已有采样作业',
  binding_missing: '未绑定主机',
  cancelled: '已取消',
  manual: '手动停止',
  project_archived: '项目归档',
  opener_unavailable: '采样组件不可用',
  unsupported_method: '采样方式不支持',
  unknown: '未知错误'
}

export const TERMINAL_STATUSES: CollectTaskStatus[] = ['completed', 'failed', 'cancelled', 'stopped']

export function isTerminalStatus(status: string): boolean {
  return TERMINAL_STATUSES.includes(status as CollectTaskStatus)
}

export const taskApi = {
  list: (projectId: string, params: { page?: number; size?: number } = {}) =>
    http.get<CollectTaskPage>(`/projects/${projectId}/collect-tasks`, { params }),
  detail: (projectId: string, taskId: string) =>
    http.get<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}`),
  create: (projectId: string, payload: CollectTaskPayload) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks`, payload),
  retry: (projectId: string, taskId: string, payload: components['schemas']['RetryRequest']) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}/retry`, payload),
  cancel: (projectId: string, taskId: string) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}/cancel`),
  remove: (projectId: string, taskId: string) =>
    http.delete<void>(`/projects/${projectId}/collect-tasks/${taskId}`),
  stopSampling: (projectId: string, taskId: string) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}/stop-sampling`),
  sampling: (projectId: string, taskId: string, params: { page?: number; size?: number } = {}) =>
    http.get<SamplingDetail>(`/projects/${projectId}/collect-tasks/${taskId}/sampling`, { params })
}


export function canResyncCloud(task: CollectTask): boolean {
  return task.method === 'cloud_api' && task.status === 'completed' && !task.failures.length
}
