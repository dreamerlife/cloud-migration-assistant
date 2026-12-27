package com.cma.discovery.domain;

import java.time.Instant;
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

    /**
     * 下发 Agent 远程控制（stop | uninstall）：广播到项目内在线的采集节点；无在线节点返回结构化错误。
     * controlId 与有效期由控制台生成，采集节点按当前活跃 Agent 实例绑定并回传执行结果。
     */
    void broadcastAgentControl(UUID tenantId, UUID projectId, String hostIp, String action,
                               UUID controlId, Instant issuedAt, Instant expiresAt);

    /** 下发 start_sampling：节点离线/未协商能力返回结构化错误（A-04）。 */
    void startSampling(UUID tenantId, UUID projectId, UUID nodeId, String taskId, SamplingControlDispatch control);

    /** 下发 stop_sampling：节点离线返回结构化错误，调用方保留 stopping 意图等待重发（A-04）。 */
    void stopSampling(UUID tenantId, UUID projectId, UUID nodeId, String taskId, SamplingControlDispatch control);

    /** 节点在线、为采集节点且当前连接已协商持续采样能力时返回 true（在线复核续期前置）。 */
    boolean samplingNodeOnline(UUID tenantId, UUID projectId, UUID nodeId);
}
