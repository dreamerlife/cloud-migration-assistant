package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.CollectTaskStatus;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CollectTaskControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private CollectTaskService service;

    private CollectTaskController controller;
    private final TenantAware principal = new TenantAware() {
        @Override
        public UUID tenantId() {
            return TENANT;
        }

        @Override
        public UUID userId() {
            return USER;
        }
    };

    @BeforeEach
    void setUp() {
        controller = new CollectTaskController(service);
    }

    private CollectTask task() {
        return new CollectTask(TASK, TENANT, PROJECT, NODE, "采集任务", "ssh", List.of("10.0.0.1"),
                new CollectTaskOptions("prod-ssh", List.of(new CollectTaskJumpHost("jump:22", "jump-ssh")),
                        List.of("system"), 14, 100),
                CollectTaskStatus.COMPLETED, 100, List.of(new CollectTaskFailure("10.0.0.2", "connect_timeout", "t")),
                USER, null, NOW, NOW, NOW, NOW);
    }

    @Test
    void listsMappedPage() {
        when(service.list(eq(TENANT), eq(PROJECT), eq(PageQuery.of(1, 20, null))))
                .thenReturn(PageResult.of(List.of(task()), 1, PageQuery.of(1, 20, null)));

        ApiResponse<PageResult<CollectTaskDtos.TaskResponse>> response =
                controller.list(principal, PROJECT, PageQuery.of(1, 20, null));

        assertEquals(1, response.data().total());
        CollectTaskDtos.TaskResponse item = response.data().items().get(0);
        assertEquals(TASK, item.id());
        assertEquals("completed", item.status());
        assertEquals("prod-ssh", item.options().credentialAlias());
        assertEquals("jump:22", item.options().jumpHosts().get(0).address());
        assertEquals(1, item.failures().size());
        assertEquals("connect_timeout", item.failures().get(0).reason());
    }

    @Test
    void createMapsRequestToCommand() {
        when(service.create(eq(TENANT), eq(PROJECT), eq(USER), org.mockito.ArgumentMatchers.any()))
                .thenReturn(task());
        CollectTaskDtos.CreateRequest request = new CollectTaskDtos.CreateRequest("采集任务", NODE, "ssh",
                List.of("10.0.0.1"), "prod-ssh",
                List.of(new CollectTaskDtos.JumpHostRequest("jump:22", "jump-ssh")),
                List.of("system"), 14, 100, true);

        ApiResponse<CollectTaskDtos.TaskResponse> response = controller.create(principal, PROJECT, request);

        ArgumentCaptor<CollectTaskService.CreateCommand> command =
                ArgumentCaptor.forClass(CollectTaskService.CreateCommand.class);
        verify(service).create(eq(TENANT), eq(PROJECT), eq(USER), command.capture());
        assertTrue(command.getValue().samplingEnabled());
        assertEquals("采集任务", command.getValue().name());
        assertEquals(NODE, command.getValue().nodeId());
        assertEquals("ssh", command.getValue().method());
        assertEquals(List.of("10.0.0.1"), command.getValue().targets());
        assertEquals("prod-ssh", command.getValue().credentialAlias());
        assertEquals("jump:22", command.getValue().jumpHosts().get(0).address());
        assertEquals("jump-ssh", command.getValue().jumpHosts().get(0).credentialAlias());
        assertEquals(14, command.getValue().perfDays());
        assertEquals(100, command.getValue().concurrency());
        assertEquals(TASK, response.data().id());
    }

    @Test
    void createAcceptsMissingOptionalLists() {
        when(service.create(eq(TENANT), eq(PROJECT), eq(USER), org.mockito.ArgumentMatchers.any()))
                .thenReturn(task());
        controller.create(principal, PROJECT, new CollectTaskDtos.CreateRequest("n", NODE, "winrm",
                List.of("10.0.0.1"), "win-cred", null, null, null, null, false));

        ArgumentCaptor<CollectTaskService.CreateCommand> command =
                ArgumentCaptor.forClass(CollectTaskService.CreateCommand.class);
        verify(service).create(eq(TENANT), eq(PROJECT), eq(USER), command.capture());
        assertTrue(command.getValue().jumpHosts().isEmpty());
    }

    @Test
    void detailRetryAndCancelDelegate() {
        when(service.get(TENANT, PROJECT, TASK)).thenReturn(task());
        when(service.retry(TENANT, PROJECT, USER, TASK, null)).thenReturn(task());
        when(service.cancel(TENANT, PROJECT, USER, TASK)).thenReturn(task());

        assertEquals(TASK, controller.detail(principal, PROJECT, TASK).data().id());
        assertEquals(TASK, controller.retry(principal, PROJECT, TASK, null).data().id());
        assertEquals(TASK, controller.cancel(principal, PROJECT, TASK).data().id());
    }

    @Test
    void deleteDelegatesToService() {
        ApiResponse<Void> response = controller.delete(principal, PROJECT, TASK);

        verify(service).delete(TENANT, PROJECT, USER, TASK);
        assertEquals(0, response.code());
        assertNull(response.data());
    }
}
