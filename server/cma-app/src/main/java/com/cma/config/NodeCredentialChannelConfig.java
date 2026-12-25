package com.cma.config;

import com.cma.discovery.domain.CredentialPayload;
import com.cma.discovery.domain.NodeCredentialChannel;
import com.cma.nodegateway.app.NodeCredentialService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.UUID;

/** 凭据下发端口装配（T2-01）：把 cma-discovery 的端口桥接到 cma-node-gateway 的节点长连接通道。 */
@Configuration
public class NodeCredentialChannelConfig {

    @Bean
    public NodeCredentialChannel nodeCredentialChannel(NodeCredentialService credentials) {
        return new NodeCredentialChannel() {
            @Override
            public boolean store(UUID tenantId, UUID projectId, UUID nodeId, CredentialPayload credential) {
                return credentials.storeCredential(tenantId, projectId, nodeId, credential.alias(),
                        credential.type().value(), credential.username(), credential.secret(),
                        credential.passphrase(), credential.autoDelete(), credential.version());
            }

            @Override
            public void delete(UUID tenantId, UUID projectId, UUID nodeId, String alias, String expectedVersion) {
                credentials.deleteCredential(tenantId, projectId, nodeId, alias, expectedVersion);
            }
        };
    }
}
