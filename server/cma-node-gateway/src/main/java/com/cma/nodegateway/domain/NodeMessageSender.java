package com.cma.nodegateway.domain;

import com.cma.node.v1.ConsoleMessage;

/** 向节点活跃流发送控制消息（T2-01）；返回 false 表示连接已关闭或发送失败。 */
@FunctionalInterface
public interface NodeMessageSender {

    boolean send(ConsoleMessage message);
}
