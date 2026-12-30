package com.cma.project.app;

import com.cma.common.BizException;
import com.cma.common.FieldViolation;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.ProjectStatus;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.platform.audit.AuditService;
import com.cma.project.domain.ActiveTaskStopper;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;
import com.cma.project.domain.ProjectMemberRepository;
import com.cma.project.domain.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 项目用例：创建、列表、详情、编辑、归档与取消归档 */
@ExtendWith(MockitoExtension.class)
class ProjectServiceTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private record TestPrincipal(UUID userId, UUID tenantId) implements TenantAware {}

    private final TenantAware principal = new TestPrincipal(USER_ID, TENANT_ID);

    @Mock
    private ProjectRepository projects;
    @Mock
    private ProjectMemberRepository members;
    @Mock
    private ProjectRoleResolver roleResolver;
    @Mock
    private ActiveTaskStopper taskStopper;
    @Mock
    private AuditService auditService;

    private ProjectService service;

    @BeforeEach
    void setUp() {
        service = new ProjectService(projects, members, roleResolver, taskStopper, auditService,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Project activeProject() {
        return Project.create(PROJECT_ID, TENANT_ID, "项目", "客户", List.of(Cloud.ALIYUN), START, END, NOW);
    }

    @Test
    void createsProjectAndAddsCreatorAsPm() {
        when(members.canServe(TENANT_ID, USER_ID)).thenReturn(true);
        Project created = service.create(principal, "项目", "客户", List.of("aliyun", "ctyun"), START, END);

        assertEquals(TENANT_ID, created.tenantId());
        assertEquals(ProjectStatus.ACTIVE, created.status());
        assertEquals(List.of(Cloud.ALIYUN, Cloud.CTYUN), created.clouds());
        verify(projects).insert(created);
        verify(members).add(created.id(), TENANT_ID, USER_ID, List.of(Role.PM));
    }

    @Test
    void rejectsUnsupportedCloudWithFieldViolation() {
        BizException e = assertThrows(BizException.class,
                () -> service.create(principal, "项目", "客户", List.of("aws"), START, END));

        assertEquals(40001, e.code());
        assertTrue(((List<?>) e.data()).contains(new FieldViolation("clouds", "不支持的目标云：aws")));
        verify(projects, never()).insert(any());
        verify(members, never()).add(any(), any(), any(), any());
    }

    @Test
    void listsOnlyProjectsTheUserBelongsTo() {
        Project project = activeProject();
        when(members.findProjectIdsByUser(USER_ID)).thenReturn(List.of(PROJECT_ID));
        when(projects.findByIds(List.of(PROJECT_ID))).thenReturn(List.of(project));
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.ARCHITECT));

        List<ProjectService.ProjectMembership> items = service.list(principal);

        assertEquals(1, items.size());
        assertEquals(project, items.get(0).project());
        assertEquals(List.of(Role.ARCHITECT), items.get(0).roles());
    }

    @Test
    void returnsEmptyListWhenUserHasNoProjects() {
        when(members.findProjectIdsByUser(USER_ID)).thenReturn(List.of());

        assertTrue(service.list(principal).isEmpty());
        verify(projects, never()).findByIds(any());
    }

    @Test
    void getsProjectDetail() {
        when(projects.findById(PROJECT_ID)).thenReturn(Optional.of(activeProject()));

        assertEquals(PROJECT_ID, service.get(PROJECT_ID).id());
    }

    @Test
    void rejectsUnknownProject() {
        when(projects.findById(PROJECT_ID)).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class, () -> service.get(PROJECT_ID));

        assertEquals(40401, e.code());
    }

    @Test
    void updatesProject() {
        when(projects.findById(PROJECT_ID)).thenReturn(Optional.of(activeProject()));

        Project updated = service.update(PROJECT_ID, "新名称", "新客户", List.of("tencent"), START, END);

        assertEquals("新名称", updated.name());
        assertEquals(List.of(Cloud.TENCENT), updated.clouds());
        verify(projects).update(updated);
    }

    @Test
    void archivesProjectAndStopsActiveTasks() {
        when(projects.findById(PROJECT_ID)).thenReturn(Optional.of(activeProject()));

        Project archived = service.archive(PROJECT_ID);

        assertEquals(ProjectStatus.ARCHIVED, archived.status());
        assertEquals(NOW, archived.archivedAt());
        verify(taskStopper).stopActiveTasks(PROJECT_ID);
        ArgumentCaptor<Project> captor = ArgumentCaptor.forClass(Project.class);
        verify(projects).update(captor.capture());
        assertEquals(ProjectStatus.ARCHIVED, captor.getValue().status());
    }

    @Test
    void unarchivesProject() {
        when(projects.findById(PROJECT_ID)).thenReturn(Optional.of(activeProject().archive(NOW)));

        Project active = service.unarchive(PROJECT_ID);

        assertEquals(ProjectStatus.ACTIVE, active.status());
        assertNull(active.archivedAt());
        verify(projects).update(active);
        verify(taskStopper, never()).stopActiveTasks(any());
    }

    @Test
    void customerCannotBecomeManagerByCreatingProject() {
        BizException error = assertThrows(BizException.class,
                () -> service.create(principal, "项目", "客户", List.of("aliyun"), START, END));
        assertEquals(40301, error.code());
        verify(projects, never()).insert(any());
    }
}
