import { http } from './http'
import type { components } from './generated/schema'

/** Agent 安装接口（T3-02）；类型来自 docs/api/openapi.json 生成合同 */
export type AgentInstallTokenPayload = components['schemas']['InstallTokenRequest']
export type AgentInstallInfo = components['schemas']['InstallInfoResponse']
export type AgentInstallToken = components['schemas']['InstallTokenResponse']
export type AgentDeployPayload = components['schemas']['DeployRequest']
export type AgentDeployResult = components['schemas']['DeployResponse']
export type AgentSkippedHost = components['schemas']['SkippedHost']

export const agentApi = {
  installInfo: (projectId: string) =>
    http.get<AgentInstallInfo>(`/projects/${projectId}/agents/install-info`),
  createInstallToken: (projectId: string, payload: AgentInstallTokenPayload) =>
    http.post<AgentInstallToken>(`/projects/${projectId}/agents/install-tokens`, payload),
  deploy: (projectId: string, payload: AgentDeployPayload) =>
    http.post<AgentDeployResult>(`/projects/${projectId}/agents/deploy`, payload)
}
