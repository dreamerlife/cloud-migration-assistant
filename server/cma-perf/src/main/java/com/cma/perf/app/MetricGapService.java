package com.cma.perf.app;

import com.cma.common.TenantContext;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricGapDetector;
import com.cma.perf.domain.MetricGapRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 性能指标断点检测与缺失时段管理服务（T3-14，P-03）。
 * 补采到达后重跑 detectAndPersistForHost，已补齐（≤ 1 小时）的缺口自动闭合并清除；
 * 仍超过 1 小时的连续无数据时段持久化到 metric_gap 供 T3-16 标灰渲染。
 * 事务在 TenantContext 建立之后开启，确保连接会话参数 app.tenant_id 与目标租户一致。
 */
@Service
public class MetricGapService {

    private final MetricGapRepository repository;
    private final TransactionTemplate transactions;

    public MetricGapService(MetricGapRepository repository, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public List<MetricGap> detectAndPersistForHost(UUID tenantId, UUID projectId, UUID hostId,
                                                   Instant windowStart, Instant windowEnd) {
        return TenantContext.callAs(tenantId.toString(), "metric-gap", () -> {
            List<MetricGap> gaps = transactions.execute(status -> {
                List<Instant> timestamps = repository.findDistinctTimestamps(tenantId, hostId, windowStart, windowEnd);
                List<MetricGap> detected = MetricGapDetector.detect(
                        tenantId, projectId, hostId, timestamps, windowEnd,
                        MetricGapDetector.DEFAULT_MAX_RECOVERABLE_GAP);
                repository.replaceGaps(tenantId, projectId, hostId, windowStart, windowEnd, detected);
                return detected;
            });
            return gaps == null ? List.of() : gaps;
        });
    }

    public List<MetricGap> findByHost(UUID tenantId, UUID projectId, UUID hostId, Instant from, Instant to) {
        return TenantContext.callAs(tenantId.toString(), "metric-gap", () ->
                repository.findByHost(tenantId, projectId, hostId, from, to));
    }
}
