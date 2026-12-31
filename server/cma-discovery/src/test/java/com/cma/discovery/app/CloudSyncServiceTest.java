package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.CloudSupplement;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CloudSyncServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T16:00:00Z");
    private final UUID tenantId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID nodeId = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    private CloudResourceRepository cloudRepo;
    private CollectTaskRepository taskRepo;
    private CredentialRepository credRepo;
    private NodeTaskChannel channel;
    private ActiveProjectGuard guard;
    private AuditService audit;
    private CloudSyncService service;

    @BeforeEach
    void setUp() {
        cloudRepo = mock(CloudResourceRepository.class);
        taskRepo = mock(CollectTaskRepository.class);
        credRepo = mock(CredentialRepository.class);
        channel = mock(NodeTaskChannel.class);
        guard = mock(ActiveProjectGuard.class);
        audit = mock(AuditService.class);
        service = new CloudSyncService(cloudRepo, taskRepo, credRepo, channel, guard, audit,
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void triggerSyncDispatchesCloudApiTaskAndRecordsAudit() {
        when(credRepo.find(tenantId, projectId, "ali-ro")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ali-ro", CredentialType.CLOUD_AK_SK,
                        nodeId, false, NOW, NOW)));

        CollectTask task = service.triggerSync(tenantId, projectId, actor,
                new CloudSyncService.TriggerCommand(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14, null));

        verify(guard).requireWritable(projectId);
        verify(taskRepo).insert(task);
        ArgumentCaptor<CollectTaskDispatch> cap = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel).dispatch(eq(tenantId), eq(projectId), eq(nodeId), cap.capture());
        assertEquals("cloud_api", cap.getValue().method());
        assertEquals(List.of("aliyun:cn-hangzhou"), cap.getValue().targets());
        assertEquals(14, cap.getValue().perfDays());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId),
                eq(AuditActions.CLOUD_SYNC), eq(task.id().toString()), any());
    }

    @Test
    void repeatRequiresAnExplicitReadyCredentialAndPreservesCompletedTaskScope() {
        UUID sourceId = UUID.randomUUID();
        CollectTask source = new CollectTask(sourceId, tenantId, projectId, nodeId, "旧任务", "cloud_api",
                List.of("aliyun:cn-hangzhou", "aliyun:cn-beijing"),
                new CollectTaskOptions("deleted", List.of(), List.of("cloud_resources", "metrics"), 30, 10),
                CollectTaskStatus.COMPLETED, 100, List.of(), actor, null, NOW, NOW, NOW, NOW);
        when(taskRepo.find(tenantId, projectId, sourceId)).thenReturn(Optional.of(source));
        when(credRepo.find(tenantId, projectId, "fresh")).thenReturn(Optional.of(new CredentialMetadata(
                tenantId, projectId, "fresh", CredentialType.CLOUD_AK_SK, nodeId, true, NOW, NOW, "v2", true, "ready")));
        List<String> regions = List.of("cn-hangzhou", "cn-beijing");
        assertThrows(BizException.class, () -> service.triggerSync(tenantId, projectId, actor,
                new CloudSyncService.TriggerCommand(nodeId, "aliyun", regions, " ", 30, sourceId)));
        assertThrows(BizException.class, () -> service.triggerSync(tenantId, projectId, actor,
                new CloudSyncService.TriggerCommand(nodeId, "aliyun", regions, "fresh", 7, sourceId)));
        assertThrows(BizException.class, () -> service.triggerSync(tenantId, projectId, actor,
                new CloudSyncService.TriggerCommand(nodeId, "aliyun", List.of("cn-beijing"), "fresh", 30, sourceId)));
        CloudSyncService.TriggerCommand command = new CloudSyncService.TriggerCommand(nodeId, "aliyun",
                regions, "fresh", 30, sourceId);
        CollectTask repeat = service.triggerSync(tenantId, projectId, actor, command);
        assertNotEquals(source.id(), repeat.id());
        assertEquals(source.targets(), repeat.targets());
        assertEquals("fresh", repeat.options().credentialAlias());
        assertEquals("v2", repeat.options().credentialVersions().get("fresh"));
        assertEquals(CollectTaskStatus.PENDING, repeat.status());
        assertEquals(CollectTaskStatus.COMPLETED, source.status());
        verify(credRepo, never()).find(tenantId, projectId, "deleted");
        when(taskRepo.find(tenantId, projectId, sourceId)).thenReturn(Optional.of(source.withCancelled(NOW)));
        assertThrows(BizException.class, () -> service.triggerSync(tenantId, projectId, actor, command));
        verify(taskRepo).insert(repeat);
    }

    @Test
    void ingestFromHostPayloadPersistsResourcesAndAdr13Supplements() {
        String payload = "{"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-1\"},"
                + "\"cloud_resources\":{"
                + "  \"disks\":[{\"id\":\"d-1\",\"name\":\"sys\"}],"
                + "  \"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"main\"}],"
                + "  \"buckets\":[{\"name\":\"oss-b1\"}],"
                + "  \"subnets\":[]"
                + "},"
                + "\"supplements\":["
                + "  {\"item\":\"memory_usage\",\"reason\":\"未装云监控组件\",\"fallback\":\"host_collect\"},"
                + "  {\"item\":\"alb_nlb\",\"reason\":\"仅覆盖SLB\",\"fallback\":\"customer_import\"}"
                + "]}";

        CloudSyncService.CloudPayload cloud = service.ingestFromHostPayload(tenantId, projectId, payload, NOW)
                .orElseThrow();

        verify(cloudRepo, times(3)).upsertResource(any(CloudResource.class));
        ArgumentCaptor<CloudSupplement> supCap = ArgumentCaptor.forClass(CloudSupplement.class);
        verify(cloudRepo, times(2)).upsertSupplement(supCap.capture());
        assertEquals("host_collect", supCap.getAllValues().get(0).fallback());
        assertEquals("customer_import", supCap.getAllValues().get(1).fallback());
        assertEquals("aliyun", cloud.provider());
        assertEquals("cn-hangzhou", cloud.region());
        assertEquals("i-1", cloud.instanceId());
        assertFalse(cloud.summary());
        assertTrue(cloud.completeSnapshot());
        assertEquals(Set.of("d-1"), cloud.resourceIdsByKind().get("disk"));
        assertEquals(Set.of("vpc-1"), cloud.resourceIdsByKind().get("vpc"));
        assertEquals(Set.of("oss-b1"), cloud.resourceIdsByKind().get("bucket"));
        assertTrue(cloud.resourceIdsByKind().get("subnet").isEmpty());
        assertTrue(cloud.failedKinds().isEmpty());

        // 多来源合并优先级：agent(1) > ssh/winrm(2) > cloud_api(3)
        assertTrue(HostSource.AGENT.priority() < HostSource.CLOUD_API.priority());
        assertTrue(HostSource.SSH.priority() < HostSource.CLOUD_API.priority());
    }

    @Test
    void ingestFromHostPayloadReportsFailedKindsAndSummary() {
        String payload = "{"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"summary\":true,"
                + "  \"errors\":{\"instance\":\"timeout\",\"disk\":\"denied\"}},"
                + "\"cloud_resources\":{\"disks\":null,\"vpcs\":[]}}";

        CloudSyncService.CloudPayload cloud = service.ingestFromHostPayload(tenantId, projectId, payload, NOW)
                .orElseThrow();

        assertTrue(cloud.summary());
        assertTrue(cloud.completeSnapshot());
        assertTrue(cloud.failedKinds().containsAll(Set.of("instance", "disk")));
        assertFalse(cloud.resourceIdsByKind().containsKey("disk"));
        assertTrue(cloud.resourceIdsByKind().get("vpc").isEmpty());
    }

    @Test
    void deleteStaleResourcesDelegatesToRepository() {
        when(cloudRepo.deleteStaleResources(tenantId, projectId, "aliyun", "cn-hangzhou", "disk", Set.of("d-2")))
                .thenReturn(1);

        assertEquals(1, service.deleteStaleResources(tenantId, projectId, "aliyun", "cn-hangzhou", "disk",
                Set.of("d-2")));
        verify(cloudRepo).deleteStaleResources(tenantId, projectId, "aliyun", "cn-hangzhou", "disk",
                Set.of("d-2"));
    }
}
