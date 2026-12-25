import { http } from './http'
import type { components } from './generated/schema'

/** 凭据接口（T2-01、T2-10、T3-04）；控制台只保存别名与元数据，响应不含凭据明文 */
export type CredentialType = 'ssh_password' | 'ssh_key' | 'winrm_password' | 'cloud_ak_sk'
export type CredentialMethod = 'ssh' | 'winrm' | 'cloud_api'

export interface CredentialInfo {
  alias: string
  type: CredentialType
  nodeId: string
  autoDelete: boolean
  createdAt: string
  updatedAt: string
  cleanupStatus?: string
  inUse?: boolean
}

/** 录入凭据请求（复用生成的 SaveRequest）；secret 只提交到请求，不持久化到前端 */
export type CredentialPayload = components['schemas']['SaveRequest']

export const CREDENTIAL_TYPE_LABEL: Record<CredentialType, string> = {
  ssh_password: 'SSH 密码',
  ssh_key: 'SSH 私钥',
  winrm_password: 'WinRM 密码',
  cloud_ak_sk: '云 API 只读 AK'
}

export const credentialApi = {
  list: (projectId: string) => http.get<CredentialInfo[]>(`/projects/${projectId}/credentials`),
  save: (projectId: string, payload: CredentialPayload) =>
    http.post<CredentialInfo>(`/projects/${projectId}/credentials`, payload),
  remove: (projectId: string, alias: string) =>
    http.delete<void>(`/projects/${projectId}/credentials/${encodeURIComponent(alias)}`)
}
