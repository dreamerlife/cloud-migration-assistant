package com.cma.config;

import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.JumpHost;
import com.cma.nodegateway.app.NodeTaskService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.UUID;

/** 采集任务下发端口装配（T2-07）：把 cma-discovery 的端口桥接到 cma-node-gateway 的节点长连接通道。 */
@Configuration
public class NodeTaskChannelConfig {

    @Bean
    public NodeTaskChannel nodeTaskChannel(NodeTaskService tasks) {
        return new NodeTaskChannel() {
            @Override
            public void dispatch(UUID tenantId, UUID projectId, UUID nodeId, CollectTaskDispatch dispatch) {
                CollectTask.Builder builder = CollectTask.newBuilder()
                        .setTaskId(empty(dispatch.taskId()))
                        .setProjectId(empty(dispatch.projectId()))
                        .setMethod(empty(dispatch.method()))
                        .addAllTargets(dispatch.targets())
                        .setCredentialAlias(empty(dispatch.credentialAlias()))
                        .addAllItems(dispatch.items())
                        .setPerfDays(dispatch.perfDays())
                        .setSamplingEnabled(dispatch.samplingEnabled())
                        .setConcurrency(dispatch.concurrency())
                        .setOperator(empty(dispatch.operator()))
                        .setInstallToken(empty(dispatch.installToken()));
                for (CollectTaskJumpHost jump : dispatch.jumpHosts()) {
                    builder.addJumpHosts(JumpHost.newBuilder()
                            .setAddress(empty(jump.address()))
                            .setCredentialAlias(empty(jump.credentialAlias())));
                }
                tasks.dispatch(tenantId, projectId, nodeId, builder.build());
            }

            @Override
            public void cancel(UUID tenantId, UUID projectId, UUID nodeId, String taskId) {
                tasks.cancel(tenantId, projectId, nodeId, taskId);
            }

            @Override
            public void broadcastAgentControl(UUID tenantId, UUID projectId, String hostIp, String action) {
                tasks.agentControl(tenantId, projectId, hostIp, action);
            }
        };
    }

    private static String empty(String value) {
        return value == null ? "" : value;
    }
}
