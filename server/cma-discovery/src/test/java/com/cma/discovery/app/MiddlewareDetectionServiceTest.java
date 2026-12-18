package com.cma.discovery.app;

import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostRole;
import com.cma.discovery.domain.MiddlewareDetection;
import com.cma.discovery.domain.MiddlewareType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-09 识别服务：按来源优先级取首个含运行时清单的快照、重新计算并替换结果与角色 */
@ExtendWith(MockitoExtension.class)
class MiddlewareDetectionServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private HostDetectionRepository repository;

    private MiddlewareDetectionService service;

    @BeforeEach
    void setUp() {
        service = new MiddlewareDetectionService(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static String nginxPayload() {
        return "{\"software\":{\"processes\":[{\"pid\":101,\"comm\":\"nginx\",\"args\":\"nginx\"}],"
                + "\"packages\":[{\"name\":\"nginx\",\"version\":\"1.20.1\",\"source\":\"rpm\"}]},"
                + "\"network\":{\"listening_ports\":[{\"protocol\":\"tcp\",\"address\":\"0.0.0.0\",\"port\":80,"
                + "\"process\":\"nginx\",\"pid\":101}]}}";
    }

    @Test
    void skipsWhenHostMissingOrArgumentsNull() {
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(false);
        service.recompute(TENANT, PROJECT, HOST);
        service.recompute(null, PROJECT, HOST);
        verify(repository, never()).findPayloadsByPriority(any(), any(), any());
        verify(repository, never()).replace(any(), any(), any(), anyList(), anyList(), any());
    }

    @Test
    void picksFirstSnapshotWithRuntimeInventoryAndReplacesDetection() {
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(true);
        when(repository.findPayloadsByPriority(TENANT, PROJECT, HOST)).thenReturn(List.of(
                "{\"system\":{\"hostname\":\"web-01\"}}",
                "not-json",
                nginxPayload()));

        service.recompute(TENANT, PROJECT, HOST);

        ArgumentCaptor<List<MiddlewareDetection>> middleware = listCaptor();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HostRole>> roles = ArgumentCaptor.forClass(List.class);
        verify(repository).replace(org.mockito.ArgumentMatchers.eq(TENANT),
                org.mockito.ArgumentMatchers.eq(PROJECT), org.mockito.ArgumentMatchers.eq(HOST),
                roles.capture(), middleware.capture(), org.mockito.ArgumentMatchers.eq(NOW));
        assertEquals(List.of(HostRole.WEB), roles.getValue());
        assertEquals(1, middleware.getValue().size());
        MiddlewareDetection detection = middleware.getValue().get(0);
        assertEquals(MiddlewareType.NGINX, detection.type());
        assertEquals("1.20.1", detection.version());
        assertEquals("nginx", detection.evidence().processName());
    }

    @Test
    void replacesWithEmptyDetectionWhenNoSnapshotHasRuntimeData() {
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(true);
        when(repository.findPayloadsByPriority(TENANT, PROJECT, HOST))
                .thenReturn(List.of("{}", "{\"system\":{\"hostname\":\"web-01\"}}"));

        service.recompute(TENANT, PROJECT, HOST);

        ArgumentCaptor<List<MiddlewareDetection>> middleware = listCaptor();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HostRole>> roles = ArgumentCaptor.forClass(List.class);
        verify(repository).replace(org.mockito.ArgumentMatchers.eq(TENANT),
                org.mockito.ArgumentMatchers.eq(PROJECT), org.mockito.ArgumentMatchers.eq(HOST),
                roles.capture(), middleware.capture(), org.mockito.ArgumentMatchers.eq(NOW));
        assertTrue(roles.getValue().isEmpty());
        assertTrue(middleware.getValue().isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static <T> ArgumentCaptor<List<T>> listCaptor() {
        return ArgumentCaptor.forClass(List.class);
    }
}
