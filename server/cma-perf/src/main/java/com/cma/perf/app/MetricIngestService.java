package com.cma.perf.app;

import com.cma.perf.domain.AgentMetricObserver;
import com.cma.perf.domain.MetricHostLookup;
import com.cma.perf.domain.MetricIngestResult;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricProjectAccess;
import com.cma.perf.domain.MetricRepository;
import com.cma.perf.domain.MetricRow;
import com.cma.perf.domain.MetricSample;
import com.cma.perf.domain.SamplingPointAuthorizer;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 节点上报指标批次入库服务（T3-12、A-04）。
 * 严格校验项目可写状态（归档抛 40302 触发上层事务与账本回滚）；
 * 无代理采样点按授权作业映射 host_id 并校验有效时间区间，Agent/云 API 点按主机 IP 解析；
 * 同一分钟冲突按来源优先级（agent > ssh/winrm > cloud_api）取优，迟到低优先级点不覆盖高优先级点。
 */
@Service
public class MetricIngestService {

    private static final Logger log = LoggerFactory.getLogger(MetricIngestService.class);

    private final MetricProjectAccess projectAccess;
    private final MetricHostLookup hostLookup;
    private final MetricRepository metricRepository;
    private final MetricPartitionMaintainer partitionMaintainer;
    private final SamplingPointAuthorizer samplingAuthorizer;
    private final AgentMetricObserver agentMetricObserver;
    private final Clock clock;

    @Autowired
    public MetricIngestService(MetricProjectAccess projectAccess,
                               MetricHostLookup hostLookup,
                               MetricRepository metricRepository,
                               MetricPartitionMaintainer partitionMaintainer,
                               SamplingPointAuthorizer samplingAuthorizer,
                               AgentMetricObserver agentMetricObserver,
                               Clock clock) {
        this.projectAccess = projectAccess;
        this.hostLookup = hostLookup;
        this.metricRepository = metricRepository;
        this.partitionMaintainer = partitionMaintainer;
        this.samplingAuthorizer = samplingAuthorizer;
        this.agentMetricObserver = agentMetricObserver;
        this.clock = clock;
    }

    /** 兼容仅验证指标入库的调用（无采样授权与 Agent 接管端口）。 */
    public MetricIngestService(MetricProjectAccess projectAccess, MetricHostLookup hostLookup,
                               MetricRepository metricRepository, MetricPartitionMaintainer partitionMaintainer) {
        this(projectAccess, hostLookup, metricRepository, partitionMaintainer, null, null, Clock.systemUTC());
    }

    @Transactional
    public MetricIngestResult ingest(UUID tenantId, UUID projectId, UUID nodeId, List<MetricSample> samples) {
        projectAccess.requireWritable(tenantId, projectId);
        if (samples == null || samples.isEmpty()) {
            return new MetricIngestResult(0, 0, 0, 0);
        }
        List<MetricSample> valid = new ArrayList<>(samples.size());
        Set<String> hostIps = new LinkedHashSet<>();
        List<UUID> samplingHosts = new ArrayList<>();
        List<Integer> samplingIndices = new ArrayList<>();
        int skippedInvalid = 0;
        for (MetricSample s : samples) {
            if (s == null || s.metric() == null || s.ts() == null || !MetricNames.isValid(s.metric())
                    || !Double.isFinite(s.avg()) || !Double.isFinite(s.max())) {
                skippedInvalid++;
                continue;
            }
            if (s.samplingId() != null && !s.samplingId().isBlank()) {
                Optional<UUID> host = samplingAuthorizer == null ? Optional.empty()
                        : samplingAuthorizer.resolveHost(tenantId, projectId, nodeId, s.samplingId(), s.ts());
                if (host.isEmpty()) {
                    skippedInvalid++;
                    continue;
                }
                samplingIndices.add(valid.size());
                samplingHosts.add(host.get());
                valid.add(s);
                continue;
            }
            if (s.hostIp() == null || s.hostIp().isBlank()) {
                skippedInvalid++;
                continue;
            }
            String ip = s.hostIp().trim();
            valid.add(s);
            hostIps.add(ip);
        }
        if (valid.isEmpty()) {
            return new MetricIngestResult(samples.size(), 0, 0, skippedInvalid);
        }

        Map<String, UUID> hostIds = hostLookup.resolveHostIdsByIp(tenantId, projectId, hostIps);
        List<MetricRow> rows = new ArrayList<>(valid.size());
        Set<LocalDate> dates = new LinkedHashSet<>();
        Map<UUID, AgentObservation> agentObservations = new LinkedHashMap<>();
        Instant now = clock.instant();
        int skippedUnknown = 0;
        Map<Integer, UUID> samplingHostByIndex = new java.util.HashMap<>();
        for (int i = 0; i < samplingIndices.size(); i++) {
            samplingHostByIndex.put(samplingIndices.get(i), samplingHosts.get(i));
        }
        for (int i = 0; i < valid.size(); i++) {
            MetricSample s = valid.get(i);
            UUID hostId;
            String source;
            if (s.samplingId() != null && !s.samplingId().isBlank()) {
                hostId = samplingHostByIndex.get(i);
                source = s.source() == null || s.source().isBlank() ? "" : s.source().trim();
            } else {
                hostId = hostIds.get(s.hostIp().trim());
                source = s.source() == null ? "" : s.source().trim();
            }
            if (hostId == null) {
                skippedUnknown++;
                continue;
            }
            rows.add(new MetricRow(tenantId, hostId, s.metric(), s.ts(), s.avg(), s.max(), source));
            dates.add(LocalDate.ofInstant(s.ts(), ZoneOffset.UTC));
            if (s.samplingId().isBlank() && "agent".equalsIgnoreCase(source)
                    && s.ts().isAfter(now.minusSeconds(120)) && s.ts().isBefore(now.plusSeconds(60))) {
                agentObservations.merge(hostId, new AgentObservation(s.hostIp().trim(), s.ts()),
                        (previous, next) -> next.ts().isAfter(previous.ts()) ? next : previous);
            }
        }
        if (rows.isEmpty()) {
            return new MetricIngestResult(samples.size(), 0, skippedUnknown, skippedInvalid);
        }
        for (LocalDate day : dates) {
            partitionMaintainer.ensurePartition(day);
        }
        int written = metricRepository.copyUpsert(rows);
        if (agentMetricObserver != null) {
            agentObservations.forEach((hostId, observation) -> {
                try {
                    agentMetricObserver.onAgentMetrics(tenantId, projectId, hostId, nodeId,
                            observation.hostIp(), observation.ts());
                } catch (RuntimeException e) {
                    log.warn("agent metric callback failed for host {}: {}", hostId, e.getMessage());
                }
            });
        }
        log.debug("ingested {} metric_1m row(s) from node {} (project={}, unknownHost={}, invalid={})",
                written, nodeId, projectId, skippedUnknown, skippedInvalid);
        return new MetricIngestResult(samples.size(), written, skippedUnknown, skippedInvalid);
    }

    private record AgentObservation(String hostIp, Instant ts) {}
}
