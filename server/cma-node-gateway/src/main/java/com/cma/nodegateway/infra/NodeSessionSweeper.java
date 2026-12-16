package com.cma.nodegateway.infra;

import com.cma.common.TenantContext;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeDirectory;
import com.cma.nodegateway.domain.NodeOnlinePolicy;
import com.cma.nodegateway.domain.NodeUploadLedger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * 节点会话维护（T1-08）：超过 90 秒没有上行消息的连接判定离线，从注册表移除并关闭；
 * 每日清理过期的上报序号账本（节点本地队列保留 7 天，账本多留一倍余量）。
 */
@Component
public class NodeSessionSweeper {

    private static final Logger log = LoggerFactory.getLogger(NodeSessionSweeper.class);
    private static final Duration LEDGER_RETENTION = Duration.ofDays(14);

    private final NodeSessionRegistry sessions;
    private final NodeDirectory directory;
    private final NodeUploadLedger ledger;
    private final Clock clock;

    public NodeSessionSweeper(NodeSessionRegistry sessions, NodeDirectory directory, NodeUploadLedger ledger,
                              Clock clock) {
        this.sessions = sessions;
        this.directory = directory;
        this.ledger = ledger;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${cma.node-gateway.sweep-interval-ms:30000}")
    public void sweep() {
        Instant now = clock.instant();
        for (NodeSessionRegistry.Entry entry : sessions.entries()) {
            if (entry.session().isExpired(now, NodeOnlinePolicy.OFFLINE_AFTER)
                    && sessions.unregister(entry.session().getNodeId(), entry)) {
                try {
                    entry.closer().run();
                } catch (RuntimeException ignored) {
                    // 连接已断开时关闭失败不影响清理
                }
                log.info("node {} marked offline after {}s without traffic", entry.session().getNodeId(),
                        NodeOnlinePolicy.OFFLINE_AFTER.toSeconds());
            }
        }
    }

    @Scheduled(cron = "0 20 3 * * *")
    public void purgeLedger() {
        Instant threshold = clock.instant().minus(LEDGER_RETENTION);
        int removed = 0;
        // 调度线程没有请求上下文；node_upload 强制行级安全后逐个租户建立上下文清理（任务 #14）
        for (UUID tenantId : directory.listTenantIds()) {
            try {
                removed += TenantContext.callAs(tenantId.toString(), null,
                        () -> ledger.purgeOlderThan(threshold));
            } catch (RuntimeException e) {
                log.warn("failed to purge node upload ledger for tenant {}: {}", tenantId, e.getMessage());
            }
        }
        if (removed > 0) {
            log.info("purged {} expired node upload ledger rows", removed);
        }
    }
}
