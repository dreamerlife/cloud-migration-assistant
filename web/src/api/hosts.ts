import { http } from './http'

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

export interface HostDetail {
  host: HostSummary
  middleware: HostMiddleware[]
  processes: HostProcess[]
  ports: HostPort[]
  disks: HostDisk[]
  partitions: HostPartition[]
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

export const hostApi = {
  list: (projectId: string, params: HostQueryParams = {}) =>
    http.get<HostPage>(`/projects/${projectId}/hosts`, { params }),
  detail: (projectId: string, hostId: string) => http.get<HostDetail>(`/projects/${projectId}/hosts/${hostId}`),
  filters: (projectId: string) => http.get<HostFilterOptions>(`/projects/${projectId}/hosts/filters`),
  sudoers: (projectId: string) =>
    http.get<string>(`/projects/${projectId}/hosts/sudoers`, { responseType: 'text' })
}
