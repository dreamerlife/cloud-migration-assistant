package com.cma.config;

import com.cma.auth.app.AccountDirectoryService;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.app.HostQueryService;
import com.cma.nodegateway.app.NodeManagementService;
import com.cma.platform.audit.AuditDirectory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** 将各模块的批量只读能力装配为审计日志展示名称解析端口。 */
@Configuration
public class AuditDirectoryConfig {

    @Bean
    public AuditDirectory auditDirectory(AccountDirectoryService accounts, NodeManagementService nodes,
                                         CollectTaskService tasks, HostQueryService hosts) {
        return new AuditDirectory() {
            @Override
            public Map<UUID, String> userNames(UUID tenantId, Collection<UUID> userIds) {
                return accounts.displayNames(tenantId, userIds);
            }

            @Override
            public Map<UUID, String> nodeNames(UUID tenantId, Collection<UUID> nodeIds) {
                return nodes.names(tenantId, nodeIds);
            }

            @Override
            public Map<UUID, String> taskNames(UUID tenantId, UUID projectId, Collection<UUID> taskIds) {
                return tasks.taskNames(tenantId, projectId, taskIds);
            }

            @Override
            public Map<UUID, String> hostNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds) {
                return hosts.hostNames(tenantId, projectId, hostIds);
            }
        };
    }
}