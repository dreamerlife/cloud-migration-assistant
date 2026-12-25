package com.cma.discovery.domain;

import java.util.UUID;

/**
 * 向选中在线采集节点的 mTLS 长连接下发凭据保存/删除请求的端口（T2-01）。
 * 实现由节点网关提供，在 cma-app 装配；业务模块不直接依赖节点网关内部结构。
 */
public interface NodeCredentialChannel {

    /** 将凭据保存到节点 vault。返回节点是否回显了版本，离线或未确认时抛出结构化业务异常。 */
    boolean store(UUID tenantId, UUID projectId, UUID nodeId, CredentialPayload credential);

    /** 从节点 vault 删除凭据；节点离线或未确认时抛出结构化业务异常 */
    void delete(UUID tenantId, UUID projectId, UUID nodeId, String alias, String expectedVersion);
}
