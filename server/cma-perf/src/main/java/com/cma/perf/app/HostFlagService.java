package com.cma.perf.app;

import com.cma.common.TenantContext;
import com.cma.perf.domain.HostFlagEvaluator;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatRepository;
import com.cma.perf.domain.MetricWindow;
import com.cma.perf.domain.OsLifecycleCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 主机负载与生命周期标签刷新服务（T3-15，P-04）。
 * 严格遵守 FORCE RLS：逐租户/项目建立 TenantContext；保留 T3-03/T3-08/T3-09/T2-07 写入的非性能标签，
 * 并根据最近一次采集任务结果维护「采集失败」标签。
 */
@Service
public class HostFlagService {

    private final MetricStatRepository metricStats;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final HostFlagEvaluator evaluator;

    public HostFlagService(MetricStatRepository metricStats, JdbcTemplate jdbc, Clock clock) {
        this.metricStats = metricStats;
        this.jdbc = jdbc;
        this.clock = clock;
        this.evaluator = new HostFlagEvaluator(OsLifecycleCatalog.loadDefault());
    }

    /** 每日 02:45（指标统计值 02:30 重算后）逐租户刷新全部活跃项目的主机标签 */
    @Scheduled(cron = "0 45 2 * * *")
    public void scheduledRefresh() {
        refreshAllActiveProjects();
    }

    /** 逐租户重算全部活跃项目的主机标签，返回更新主机数（供定时任务与触发刷新复用） */
    public int refreshAllActiveProjects() {
        List<UUID> tenants = jdbc.queryForList("select id from tenant", UUID.class);
        int total = 0;
        for (UUID tenantId : tenants) {
            Integer updated = TenantContext.callAs(tenantId.toString(), "host-flags-scheduler", () -> {
                List<UUID> projects = jdbc.queryForList(
                        "select id from project where tenant_id = ? and status = 'active'",
                        UUID.class, tenantId);
                int count = 0;
                for (UUID projectId : projects) {
                    count += refreshProjectFlags(tenantId, projectId);
                }
                return count;
            });
            total += updated == null ? 0 : updated;
        }
        return total;
    }

    public int refreshProjectFlags(UUID tenantId, UUID projectId) {
        LocalDate todayUtc = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        return TenantContext.callAs(tenantId.toString(), "host-flags", () -> {
            Map<UUID, List<MetricStat>> statsByHost = metricStats.findByProject(tenantId, projectId);
            Map<UUID, Double> spanDaysByHost = loadCollectionSpanDays(tenantId, projectId);
            Map<UUID, Boolean> failedByHost = loadLastCollectFailed(tenantId, projectId);
            List<HostRow> hosts = jdbc.query(
                    "select id, os_name, os_version, app_id, flags from host where tenant_id = ? and project_id = ?",
                    (rs, rowNum) -> {
                        Array arr = rs.getArray(5);
                        List<String> flags = arr == null ? List.of() : Arrays.asList((String[]) arr.getArray());
                        return new HostRow(
                                rs.getObject(1, UUID.class),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getObject(4, UUID.class),
                                flags);
                    }, tenantId, projectId);
            int updated = 0;
            for (HostRow host : hosts) {
                List<MetricStat> hostStats = statsByHost.getOrDefault(host.id(), List.of());
                Double cpuP95 = p95Of(hostStats, MetricNames.CPU);
                Double memP95 = p95Of(hostStats, MetricNames.MEM);
                Double diskUsedP95 = p95Of(hostStats, MetricNames.DISK_USED);
                double spanDays = spanDaysByHost.getOrDefault(host.id(), 0.0);

                List<String> newFlags = evaluator.evaluate(new HostFlagEvaluator.Input(
                        cpuP95, memP95, diskUsedP95, spanDays,
                        host.osName(), host.osVersion(), host.appId() == null, host.flags(),
                        failedByHost.get(host.id())), todayUtc);
                if (!newFlags.equals(host.flags())) {
                    jdbc.update(con -> {
                        var ps = con.prepareStatement("update host set flags = ?, updated_at = now() where tenant_id = ? and id = ?");
                        ps.setArray(1, con.createArrayOf("text", newFlags.toArray(String[]::new)));
                        ps.setObject(2, tenantId);
                        ps.setObject(3, host.id());
                        return ps;
                    });
                    updated++;
                }
            }
            return updated;
        });
    }

    private Map<UUID, Double> loadCollectionSpanDays(UUID tenantId, UUID projectId) {
        Map<UUID, Double> out = new HashMap<>();
        jdbc.query("""
                select m.host_id, min(m.ts), max(m.ts)
                from metric_1m m
                join host h on h.id = m.host_id and h.tenant_id = m.tenant_id
                where m.tenant_id = ? and h.project_id = ?
                group by m.host_id
                """, rs -> {
            Instant minTs = rs.getTimestamp(2).toInstant();
            Instant maxTs = rs.getTimestamp(3).toInstant();
            double days = Duration.between(minTs, maxTs).toSeconds() / 86400.0;
            out.put(rs.getObject(1, UUID.class), days);
        }, tenantId, projectId);
        return out;
    }

    /**
     * 计算每台主机最近一次采集任务（completed / failed）是否失败：
     * 仅当最新相关任务的 failures 包含该主机 IP 或主机名时为 true；无相关任务时保持既有标签。
     */
    private Map<UUID, Boolean> loadLastCollectFailed(UUID tenantId, UUID projectId) {
        Map<UUID, Boolean> out = new HashMap<>();
        jdbc.query("""
                with host_targets as (
                    select h.id, h.tenant_id, h.project_id,
                           lower(coalesce(host(h.ip), '')) as ip_text,
                           lower(coalesce(h.hostname, '')) as hostname_text
                    from host h
                    where h.tenant_id = ? and h.project_id = ?
                ),
                latest_task as (
                    select distinct on (ht.id) ht.id as host_id, t.failures
                    from host_targets ht
                    join collect_task t on t.tenant_id = ht.tenant_id and t.project_id = ht.project_id
                    where t.status in ('completed', 'failed')
                      and exists (
                          select 1 from jsonb_array_elements_text(t.targets) tg
                          where lower(tg) = ht.ip_text or lower(tg) = ht.hostname_text
                      )
                    order by ht.id, t.created_at desc, t.id desc
                )
                select lt.host_id,
                       exists (
                           select 1 from jsonb_array_elements(lt.failures) f
                           join host_targets ht2 on ht2.id = lt.host_id
                           where lower(coalesce(f->>'target', '')) = ht2.ip_text
                              or lower(coalesce(f->>'target', '')) = ht2.hostname_text
                       ) as failed
                from latest_task lt
                """, rs -> {
            out.put(rs.getObject(1, UUID.class), rs.getBoolean(2));
        }, tenantId, projectId);
        return out;
    }

    /**
     * 负载标签固定使用 14 天窗口的 P95（PRD P-02/P-04 默认窗口）。
     * metric_stat 可能同时存在 7/14/30 天窗口的历史重算行，不能按任意首行取值。
     */
    private static Double p95Of(List<MetricStat> list, String metric) {
        for (MetricStat stat : list) {
            if (metric.equals(stat.metric()) && stat.windowDays() == MetricWindow.DEFAULT_DAYS) {
                return stat.p95();
            }
        }
        return null;
    }

    private record HostRow(UUID id, String osName, String osVersion, UUID appId, List<String> flags) {}
}
