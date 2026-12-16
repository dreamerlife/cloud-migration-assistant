package com.cma.nodegateway.domain;

import com.cma.node.v1.NodeMessage;

/**
 * 节点上报处理器端口：按消息类型落库。主机、指标、连接、审计等批次由后续任务实现并注册，
 * 本任务只提供分发与按序号幂等。
 */
public interface NodeReportHandler {

    boolean supports(NodeMessage.BodyCase body);

    /** 处理一次上报；仅在序号首次入账时调用 */
    void handle(NodeRecord node, NodeMessage message);
}
