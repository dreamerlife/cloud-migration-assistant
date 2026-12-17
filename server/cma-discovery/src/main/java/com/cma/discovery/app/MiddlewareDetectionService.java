package com.cma.discovery.app;

import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostInventory;
import com.cma.discovery.domain.MiddlewareDetector;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/**
 * 主机中间件/数据库识别与角色推断（T2-09，D-10）：主机上报落库后基于 host_snapshot 重新识别。
 * 识别数据源按来源优先级（agent > 无代理 > 云 API > 导入清单）取首个含运行时清单（进程/端口/软件包/服务/挂载）
 * 的快照，同来源取最新；不跨快照累积陈旧结果，导入清单等低优先级精简快照不会覆盖已有识别结果。
 */
@Service
public class MiddlewareDetectionService {

    private final HostDetectionRepository repository;
    private final ObjectMapper mapper;
    private final Clock clock;

    public MiddlewareDetectionService(HostDetectionRepository repository, ObjectMapper mapper, Clock clock) {
        this.repository = repository;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public void recompute(UUID tenantId, UUID projectId, UUID hostId) {
        if (tenantId == null || projectId == null || hostId == null
                || !repository.hostExists(tenantId, projectId, hostId)) {
            return;
        }
        List<String> payloads = repository.findPayloadsByPriority(tenantId, projectId, hostId);
        HostInventory inventory = HostInventory.empty();
        for (String payload : payloads) {
            HostInventory candidate = HostInventory.parse(payload, mapper);
            if (candidate.hasData()) {
                inventory = candidate;
                break;
            }
        }
        MiddlewareDetector.Result result = MiddlewareDetector.detect(inventory);
        repository.replace(tenantId, projectId, hostId, result.roles(), result.middleware(), clock.instant());
    }
}
