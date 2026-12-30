import { http } from './http'

/** 节点列表项（GET /projects/{projectId}/nodes，T1-08） */
export interface NodeInfo {
  id: string
  projectId: string
  /** collect | migrate */
  mode: string
  name: string
  version: string | null
  /** 由最后心跳派生：90 秒内无上行消息即离线 */
  online: boolean
  lastSeen: string | null
  registeredAt: string | null
  certExpiresAt: string | null
  lastSeq: number
  revoked: boolean
  /** 节点在 Hello 上报的 Agent 接入地址（host:port）；旧节点或未配置为空 */
  agentAdvertiseAddr?: string | null
}

export type NodeMode = 'collect' | 'migrate'

/** 注册令牌：明文只返回一次，24 小时有效、单次使用 */
export interface RegistrationToken {
  token: string
  mode: string
  expiresAt: string
}

/** 节点接入信息：生成注册命令时使用 */
export interface RegistrationInfo {
  /** 控制台对外暴露的 gRPC 握手地址（host:port）；未配置时为 null */
  grpcAddress: string | null
}

export const NODE_MODE_NAME: Record<string, string> = { collect: '采集', migrate: '迁移' }

/** 节点管理接口（T1-08、T1-12） */
export const nodeApi = {
  list: (projectId: string) => http.get<NodeInfo[]>(`/projects/${projectId}/nodes`),
  registrationInfo: (projectId: string) =>
    http.get<RegistrationInfo>(`/projects/${projectId}/nodes/registration-info`),
  createToken: (projectId: string, mode: NodeMode) =>
    http.post<RegistrationToken>(`/projects/${projectId}/nodes/registration-tokens`, { mode }),
  revoke: (projectId: string, nodeId: string) => http.delete<void>(`/projects/${projectId}/nodes/${nodeId}`)
}
