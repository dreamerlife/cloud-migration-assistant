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
  retry: (projectId: string, taskId: string) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}/retry`),
  cancel: (projectId: string, taskId: string) =>
    http.post<CollectTask>(`/projects/${projectId}/collect-tasks/${taskId}/cancel`)
}
