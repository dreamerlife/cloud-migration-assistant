package com.cma.perf.app;

import com.cma.common.TenantContext;
import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatRepository;
import com.cma.perf.domain.MetricWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 主机指标统计计算与查询服务（T3-13，P-01 / P-02）。
 * 为 T3-15（负载标签）、T3-16（主机详情曲线）和 T4-12（每 24 小时重算评估）提供统一入口。
 * 定时任务按租户逐一建立 TenantContext 执行，严格遵守 FORCE ROW LEVEL SECURITY。
 */
@Service
public class MetricStatService {

    private static final Logger log = LoggerFactory.getLogger(MetricStatService.class);

    private final MetricStatRepository stats;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public MetricStatService(MetricStatRepository stats, JdbcTemplate jdbc, Clock clock) {
        this.stats = stats;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 按项目与窗口（7 / 14 / 30 天，默认 14）重算并写入 metric_stat */
    public int recomputeProject(UUID tenantId, UUID projectId, int windowDays) {
        int days = MetricWindow.normalize(windowDays);
        return TenantContext.callAs(tenantId.toString(), "metric-stat", () ->
                stats.recomputeForProject(tenantId, projectId, days, clock.instant()));
    }

    /** 按主机与窗口（7 / 14 / 30 天，默认 14）重算并写入 metric_stat */
    public int recomputeHost(UUID tenantId, UUID hostId, int windowDays) {
        int days = MetricWindow.normalize(windowDays);
        return TenantContext.callAs(tenantId.toString(), "metric-stat", () ->
                stats.recomputeForHost(tenantId, hostId, days, clock.instant()));
    }

    /** 查询单台主机最新统计值 */
    public List<MetricStat> findByHost(UUID tenantId, UUID hostId) {
        return TenantContext.callAs(tenantId.toString(), "metric-stat", () ->
                stats.findByHost(tenantId, hostId));
    }

    /** 查询项目下全部主机最新统计值（按 hostId 分组） */
    public Map<UUID, List<MetricStat>> findByProject(UUID tenantId, UUID projectId) {
        return TenantContext.callAs(tenantId.toString(), "metric-stat", () ->
                stats.findByProject(tenantId, projectId));
    }

    /** 每日 02:30 逐租户重算全部活跃项目的 14 天性能统计值（幂等） */
    @Scheduled(cron = "0 30 2 * * *")
    public void scheduledRecompute() {
        recomputeAllActiveProjects();
    }

    /** 逐租户重算全部活跃项目的 14 天性能统计值，返回写入/更新行数（供定时任务与测试/触发重算复用） */
    public int recomputeAllActiveProjects() {
        List<UUID> tenants = jdbc.queryForList("select id from tenant", UUID.class);
        Instant now = clock.instant();
        int total = 0;
        for (UUID tenantId : tenants) {
            Integer updated = TenantContext.callAs(tenantId.toString(), "metric-stat-scheduler", () -> {
                List<UUID> projects = jdbc.queryForList(
                        "select id from project where tenant_id = ? and status = 'active'",
                        UUID.class, tenantId);
                int count = 0;
                for (UUID projectId : projects) {
                    count += stats.recomputeForProject(tenantId, projectId, MetricWindow.DEFAULT_DAYS, now);
                }
                return count;
            });
            total += updated == null ? 0 : updated;
        }
        if (total > 0) {
            log.info("recomputed {} metric_stat row(s) across {} tenant(s)", total, tenants.size());
        }
        return total;
    }
}
