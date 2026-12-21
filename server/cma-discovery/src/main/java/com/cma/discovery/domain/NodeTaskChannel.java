package com.cma.discovery.domain;

import java.util.UUID;

/**
 * 向项目在线采集节点下发任务与取消指令的端口（T2-07）。
 * 实现由节点网关提供，在 cma-app 装配；业务模块不直接依赖节点网关内部结构。
 * 节点离线或发送失败时抛出结构化业务异常（50301）。
 */
public interface NodeTaskChannel {

    /** 下发采集任务（CollectTask）；节点离线/非采集节点/已注销返回结构化错误 */
    void dispatch(UUID tenantId, UUID projectId, UUID nodeId, CollectTaskDispatch task);

    /** 下发取消指令（TaskControl{action: "cancel"}）；节点离线返回结构化错误 */
    void cancel(UUID tenantId, UUID projectId, UUID nodeId, String taskId);

    /** 下发 Agent 远程控制（stop | uninstall）：广播到项目内在线的采集节点；无在线节点返回结构化错误 */
    void broadcastAgentControl(UUID tenantId, UUID projectId, String hostIp, String action);
}
