package com.cma.nodegateway.infra;

import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeOnlinePolicy;
import com.cma.nodegateway.domain.NodeUploadLedger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 节点会话维护（T1-08）：超过 90 秒没有上行消息的连接判定离线，从注册表移除并关闭；
 * 每日清理过期的上报序号账本（节点本地队列保留 7 天，账本多留一倍余量）。
 */
@Component
public class NodeSessionSweeper {

    private static final Logger log = LoggerFactory.getLogger(NodeSessionSweeper.class);
    private static final Duration LEDGER_RETENTION = Duration.ofDays(14);

    private final NodeSessionRegistry sessions;
    private final NodeUploadLedger ledger;
    private final Clock clock;

    public NodeSessionSweeper(NodeSessionRegistry sessions, NodeUploadLedger ledger, Clock clock) {
        this.sessions = sessions;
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
        int removed = ledger.purgeOlderThan(clock.instant().minus(LEDGER_RETENTION));
        if (removed > 0) {
            log.info("purged {} expired node upload ledger rows", removed);
        }
    }
}
