package com.cma.perf.app;

import com.cma.perf.domain.MetricHostLookup;
import com.cma.perf.domain.MetricIngestResult;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricProjectAccess;
import com.cma.perf.domain.MetricRepository;
import com.cma.perf.domain.MetricRow;
import com.cma.perf.domain.MetricSample;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 节点上报指标批次入库服务（T3-12，P-01）。
 * 严格校验项目可写状态（归档抛 40302 触发上层事务与账本回滚），
 * 在当前租户与项目内解析 host_ip -> host_id，自动补齐目标日分区，经 PostgreSQL COPY 幂等写入 metric_1m。
 */
@Service
public class MetricIngestService {

    private static final Logger log = LoggerFactory.getLogger(MetricIngestService.class);

    private final MetricProjectAccess projectAccess;
    private final MetricHostLookup hostLookup;
    private final MetricRepository metricRepository;
    private final MetricPartitionMaintainer partitionMaintainer;

    public MetricIngestService(MetricProjectAccess projectAccess,
                               MetricHostLookup hostLookup,
                               MetricRepository metricRepository,
                               MetricPartitionMaintainer partitionMaintainer) {
        this.projectAccess = projectAccess;
        this.hostLookup = hostLookup;
        this.metricRepository = metricRepository;
        this.partitionMaintainer = partitionMaintainer;
    }

    @Transactional
    public MetricIngestResult ingest(UUID tenantId, UUID projectId, UUID nodeId, List<MetricSample> samples) {
        projectAccess.requireWritable(tenantId, projectId);
        if (samples == null || samples.isEmpty()) {
            return new MetricIngestResult(0, 0, 0, 0);
        }
        List<MetricSample> valid = new ArrayList<>(samples.size());
        Set<String> hostIps = new LinkedHashSet<>();
        int skippedInvalid = 0;
        for (MetricSample s : samples) {
            if (s == null || s.hostIp() == null || s.hostIp().isBlank() || s.ts() == null
                    || !MetricNames.isValid(s.metric())
                    || !Double.isFinite(s.avg()) || !Double.isFinite(s.max())) {
                skippedInvalid++;
                continue;
            }
            String ip = s.hostIp().trim();
            valid.add(new MetricSample(ip, s.metric(), s.ts(), s.avg(), s.max()));
            hostIps.add(ip);
        }
        if (valid.isEmpty()) {
            return new MetricIngestResult(samples.size(), 0, 0, skippedInvalid);
        }

        Map<String, UUID> hostIds = hostLookup.resolveHostIdsByIp(tenantId, projectId, hostIps);
        List<MetricRow> rows = new ArrayList<>(valid.size());
        Set<LocalDate> dates = new LinkedHashSet<>();
        int skippedUnknown = 0;
        for (MetricSample s : valid) {
            UUID hostId = hostIds.get(s.hostIp());
            if (hostId == null) {
                skippedUnknown++;
                continue;
            }
            rows.add(new MetricRow(tenantId, hostId, s.metric(), s.ts(), s.avg(), s.max()));
            dates.add(LocalDate.ofInstant(s.ts(), ZoneOffset.UTC));
        }
        if (rows.isEmpty()) {
            return new MetricIngestResult(samples.size(), 0, skippedUnknown, skippedInvalid);
        }
        for (LocalDate day : dates) {
            partitionMaintainer.ensurePartition(day);
        }
        int written = metricRepository.copyUpsert(rows);
        log.debug("ingested {} metric_1m row(s) from node {} (project={}, unknownHost={}, invalid={})",
                written, nodeId, projectId, skippedUnknown, skippedInvalid);
        return new MetricIngestResult(samples.size(), written, skippedUnknown, skippedInvalid);
    }
}
