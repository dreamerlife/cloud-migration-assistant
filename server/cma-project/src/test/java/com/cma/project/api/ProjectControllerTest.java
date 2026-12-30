package com.cma.project.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.ProjectRoleContext;
import com.cma.common.ProjectStatus;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.project.app.ProjectService;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 项目接口：列表、创建、详情、编辑、归档与取消归档的参数传递与响应映射 */
@ExtendWith(MockitoExtension.class)
class ProjectControllerTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private record TestPrincipal(UUID userId, UUID tenantId) implements TenantAware {}

    private final TenantAware principal = new TestPrincipal(USER_ID, TENANT_ID);

    @Mock
    private ProjectService projectService;

    private ProjectController controller() {
        return new ProjectController(projectService);
    }

    private static Project project() {
        return Project.create(PROJECT_ID, TENANT_ID, "项目", "客户", List.of(Cloud.ALIYUN), START, END, NOW);
    }

    private static ProjectRequest request() {
        return new ProjectRequest("项目", "客户", List.of("aliyun"), START, END);
    }

    @AfterEach
    void clear() {
        ProjectRoleContext.clear();
    }

    @Test
    void listsProjectsWithRole() {
        when(projectService.list(principal))
                .thenReturn(List.of(new ProjectService.ProjectMembership(project(), List.of(Role.ARCHITECT))));

        var data = controller().list(principal).data();

        assertEquals(1, data.size());
        assertEquals(PROJECT_ID, data.get(0).id());
        assertEquals(List.of(Role.ARCHITECT), data.get(0).roles());
        assertEquals(List.of("aliyun"), data.get(0).clouds());
        assertEquals("active", data.get(0).status());
    }

    @Test
    void createsProjectWithCreatorAsPm() {
        when(projectService.create(principal, "项目", "客户", List.of("aliyun"), START, END)).thenReturn(project());

        var data = controller().create(principal, request()).data();

        assertEquals(List.of(Role.PM), data.roles());
        assertEquals(180, data.retentionDays());
    }

    @Test
    void returnsDetailWithCurrentRole() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.ENGINEER));
        when(projectService.get(PROJECT_ID)).thenReturn(project());

        var data = controller().detail(PROJECT_ID).data();

        assertEquals("项目", data.name());
        assertEquals(List.of(Role.ENGINEER), data.roles());
    }

    @Test
    void updatesProject() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.PM));
        when(projectService.update(PROJECT_ID, "项目", "客户", List.of("aliyun"), START, END))
                .thenReturn(project());

        assertEquals(PROJECT_ID, controller().update(PROJECT_ID, request()).data().id());
    }

    @Test
    void archivesProject() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.PM));
        when(projectService.archive(PROJECT_ID)).thenReturn(project().archive(NOW));

        var data = controller().archive(PROJECT_ID).data();

        assertEquals("archived", data.status());
        assertEquals(NOW, data.archivedAt());
        verify(projectService).archive(PROJECT_ID);
    }

    @Test
    void unarchivesProject() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.PM));
        when(projectService.unarchive(PROJECT_ID)).thenReturn(project());

        assertEquals("active", controller().unarchive(PROJECT_ID).data().status());
        verify(projectService).unarchive(PROJECT_ID);
    }

    @Test
    void propagatesBusinessException() {
        when(projectService.get(PROJECT_ID)).thenThrow(new BizException(ErrorCode.NOT_FOUND, "项目不存在"));

        BizException e = assertThrows(BizException.class, () -> controller().detail(PROJECT_ID));

        assertEquals(40401, e.code());
    }

    @Test
    void mapsArchivedStatusToLowerCase() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.PM));
        Project archived = project().archive(NOW);
        when(projectService.get(PROJECT_ID)).thenReturn(archived);

        assertEquals(ProjectStatus.ARCHIVED, archived.status());
        assertEquals("archived", controller().detail(PROJECT_ID).data().status());
    }
}
