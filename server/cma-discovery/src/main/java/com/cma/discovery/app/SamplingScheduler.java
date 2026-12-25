package com.cma.discovery.app;

import com.cma.common.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** 无代理采样控制台定时核对（A-04）：逐租户推进到期/授权耗尽、在线续期与指令补发。 */
@Component
public class SamplingScheduler {

    private static final Logger log = LoggerFactory.getLogger(SamplingScheduler.class);

    private final SamplingService sampling;
    private final JdbcTemplate jdbc;

    public SamplingScheduler(SamplingService sampling, JdbcTemplate jdbc) {
        this.sampling = sampling;
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelayString = "${cma.discovery.sampling-tick-ms:30000}")
    public void scheduledTick() {
        int changed = tick();
        if (changed > 0) {
            log.debug("sampling scheduler updated {} job(s)", changed);
        }
    }

    /** 返回本次状态推进/续期的作业数（测试与诊断可复用）。 */
    public int tick() {
        List<UUID> tenants = jdbc.queryForList("select id from tenant", UUID.class);
        int changed = 0;
        for (UUID tenantId : tenants) {
            try {
                Integer count = TenantContext.callAs(tenantId.toString(), "sampling-scheduler",
                        () -> sampling.reconcileTenant(tenantId));
                changed += count == null ? 0 : count;
            } catch (RuntimeException e) {
                log.warn("sampling reconcile failed for tenant {}: {}", tenantId, e.getMessage());
            }
        }
        return changed;
    }
}
