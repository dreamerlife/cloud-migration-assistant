import { http } from './http'
import type { components } from './generated/schema'

export type HostMetricsResponse = components['schemas']['HostMetricsResponse']
export type HostMetricPoint = components['schemas']['HostMetricPointResponse']
export type HostMetricStat = components['schemas']['HostMetricStatResponse']
export type HostMetricGap = components['schemas']['MetricGapResponse']
export type HostMetricsQuery = { days?: 7 | 14 | 30; metrics?: string }

/** 资源清单接口（T2-11）；字段与 docs/api/openapi.json 生成的 SummaryResponse / DetailResponse 一致 */
export interface HostSummary {
  id: string
  projectId: string
  ip: string | null
  hostname: string | null
  osName: string | null
  osVersion: string | null
  vcpu: number | null
  memGb: number | null
  appId: string | null
  appName: string | null
  sources: string[]
  flags: string[]
  roles: string[]
  fieldSources: Record<string, string>
  updatedAt: string
  powerStatus?: HostPowerStatus
  powerStatusAt?: string | null
  /** 当前 Agent 状态（与历史来源 sources 解耦）：installed / stopped / uninstalled；未安装为空 */
  agentStatus?: HostAgentStatus | null
  agentLastSeenAt?: string | null
  agentControlAt?: string | null
  /** 云侧公网地址（EIP/固定公网 IP），仅云 API 同步刷新；旧接口无此字段时按空处理 */
  publicIps?: string[]
}

export type HostPowerStatus = NonNullable<components['schemas']['SummaryResponse']['powerStatus']>

export const HOST_POWER_STATUS_LABEL: Record<HostPowerStatus, string> = {
  running: '运行中',
  stopped: '已关机',
  starting: '启动中',
  stopping: '关机中',
  restarting: '重启中',
  creating: '创建中',
  error: '异常',
  unknown: '未知',
  none: '无数据'
}

export type HostAgentStatus = 'installed' | 'stopped' | 'uninstalled'
export type HostAgentState = HostAgentStatus | 'none'

export const HOST_AGENT_STATUS_LABEL: Record<HostAgentState, string> = {
  installed: '已安装',
  stopped: '已停止',
  uninstalled: '已卸载',
  none: '未安装'
}

/** 当前 Agent 状态：旧接口无 agentStatus 时仅以 sources 兼容历史 Agent 主机 */
export function hostAgentState(host: Pick<HostSummary, 'agentStatus' | 'sources'>): HostAgentState {
  if (host.agentStatus === 'installed' || host.agentStatus === 'stopped' || host.agentStatus === 'uninstalled') {
    return host.agentStatus
  }
  return host.agentStatus === undefined && host.sources.includes('agent') ? 'installed' : 'none'
}

/** 控制入口禁用原因；空串表示可控制 */
export function agentControlDisabledReason(host: Pick<HostSummary, 'agentStatus' | 'sources'>): string {
  const state = hostAgentState(host)
  if (state === 'uninstalled') return 'Agent 已卸载'
  if (state === 'stopped') return 'Agent 已停止，请在主机重新启动 Agent 后再操作'
  return ''
}

export interface HostMiddleware {
  type: string
  version: string | null
  instanceKey: string
  evidence: Record<string, unknown>
}

export interface HostProcess {
  pid: number
  user: string | null
  comm: string | null
  args: string | null
}

export interface HostPort {
  protocol: string | null
  address: string | null
  port: number
  process: string | null
  pid: number
}

export interface HostDisk {
  name: string
  type: string | null
  model: string | null
  sizeBytes: number
  rotational: boolean | null
  mountpoint: string | null
}

export interface HostPartition {
  device: string | null
  mountpoint: string | null
  fstype: string | null
  sizeBytes: number
  usedBytes: number
  availableBytes: number
}

export interface HostSamplingInfo {
  status: string
  method: string
  lastSampledAt: string | null
  expiresAt: string | null
  failureCount: number
  failureReason: string | null
  stopReason: string | null
  updatedAt: string | null
}

export interface HostDetail {
  host: HostSummary
  middleware: HostMiddleware[]
  processes: HostProcess[]
  ports: HostPort[]
  disks: HostDisk[]
  partitions: HostPartition[]
  sampling?: HostSamplingInfo | null
}

export interface HostApplicationOption {
  id: string
  name: string
}

export interface HostFilterOptions {
  applications: HostApplicationOption[]
  sources: string[]
  tags: string[]
}

export interface HostPage {
  items: HostSummary[]
  total: number
  page: number
  size: number
}

export interface HostQueryParams {
  page?: number
  size?: number
  keyword?: string
  source?: string
  appId?: string
  tag?: string
  powerStatus?: HostPowerStatus
  agentStatus?: HostAgentState
}

export const HOST_SOURCE_LABEL: Record<string, string> = {
  agent: 'Agent',
  ssh: 'SSH',
  winrm: 'WinRM',
  cloud_api: '云 API',
  import: '导入清单'
}

export const HOST_ROLE_LABEL: Record<string, string> = {
  database: '数据库',
  cache: '缓存',
  file: '文件',
  web: 'Web',
  app: '应用'
}

export const HOST_MIDDLEWARE_LABEL: Record<string, string> = {
  nginx: 'Nginx',
  apache: 'Apache',
  tomcat: 'Tomcat',
  iis: 'IIS',
  mysql: 'MySQL',
  postgresql: 'PostgreSQL',
  redis: 'Redis',
  oracle: 'Oracle',
  sql_server: 'SQL Server',
  mongodb: 'MongoDB'
}

export const HOST_FIELD_LABEL: Record<string, string> = {
  ip: 'IP',
  hostname: '主机名',
  os_name: '操作系统',
  os_version: '系统版本',
  vcpu: 'vCPU',
  mem_gb: '内存'
}

export type HostFlagTagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

export const HOST_FLAG_TAG_TYPE: Record<string, HostFlagTagType> = {
  闲置: 'info',
  高负载: 'danger',
  磁盘瓶颈: 'warning',
  系统停止维护: 'danger',
  未归属应用: 'info',
  依赖不完整: 'warning',
  未采集: 'info',
  清单外: 'warning',
  采集失败: 'danger'
}

export function hostFlagTagType(flag: string): HostFlagTagType {
  return HOST_FLAG_TAG_TYPE[flag] ?? 'info'
}

export const hostApi = {
  list: (projectId: string, params: HostQueryParams = {}) =>
    http.get<HostPage>(`/projects/${projectId}/hosts`, { params }),
  detail: (projectId: string, hostId: string) => http.get<HostDetail>(`/projects/${projectId}/hosts/${hostId}`),
  metrics: (projectId: string, hostId: string, params: HostMetricsQuery = {}) =>
    http.get<HostMetricsResponse>(`/projects/${projectId}/hosts/${hostId}/metrics`, { params }),
  filters: (projectId: string) => http.get<HostFilterOptions>(`/projects/${projectId}/hosts/filters`),
  sudoers: (projectId: string) =>
    http.get<string>(`/projects/${projectId}/hosts/sudoers`, { responseType: 'text' })
}
