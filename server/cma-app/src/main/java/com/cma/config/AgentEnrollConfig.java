package com.cma.config;

import com.cma.discovery.app.AgentInstallTokenService;
import com.cma.nodegateway.domain.AgentInstallTokenValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Agent 安装令牌校验端口装配（T3-03）：把节点网关的校验端口桥接到 cma-discovery 的令牌服务，
 * 业务模块之间不直接依赖。
 */
@Configuration
public class AgentEnrollConfig {

    @Bean
    public AgentInstallTokenValidator agentInstallTokenValidator(AgentInstallTokenService tokens) {
        return (tenantId, projectId, nodeId, token) -> tokens
                .validateAndConsume(tenantId, projectId, nodeId, token)
                .map(grant -> new AgentInstallTokenValidator.Grant(grant.tokenId(), grant.projectId()));
    }
}
