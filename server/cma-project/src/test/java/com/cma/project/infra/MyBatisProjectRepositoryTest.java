package com.cma.project.infra;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.cma.common.ProjectStatus;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 项目仓储：实体与领域对象互转、按标识查询 */
@ExtendWith(MockitoExtension.class)
class MyBatisProjectRepositoryTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private ProjectMapper mapper;

    private MyBatisProjectRepository repository;

    @BeforeEach
    void setUp() {
        repository = new MyBatisProjectRepository(mapper);
    }

    private static Project project() {
        return Project.create(PROJECT_ID, TENANT_ID, "项目", "客户", List.of(Cloud.ALIYUN, Cloud.CTYUN),
                START, END, NOW);
    }

    private static ProjectEntity entity(String status) {
        ProjectEntity entity = new ProjectEntity();
        entity.setId(PROJECT_ID);
        entity.setTenantId(TENANT_ID);
        entity.setName("项目");
        entity.setCustomer("客户");
        entity.setClouds(new String[]{"aliyun", "ctyun"});
        entity.setStartDate(START);
        entity.setEndDate(END);
        entity.setStatus(status);
        entity.setRetentionDays(180);
        entity.setCreatedAt(NOW);
        entity.setUpdatedAt(NOW);
        return entity;
    }

    @Test
    void insertsEntityWithCloudCodes() {
        repository.insert(project());

        ArgumentCaptor<ProjectEntity> captor = ArgumentCaptor.forClass(ProjectEntity.class);
        verify(mapper).insert(captor.capture());
        ProjectEntity saved = captor.getValue();
        assertEquals(PROJECT_ID, saved.getId());
        assertEquals("active", saved.getStatus());
        assertArrayEquals(new String[]{"aliyun", "ctyun"}, saved.getClouds());
        assertNull(saved.getArchivedAt());
    }

    @Test
    void updatesEntityIncludingNullArchivedAt() {
        Project active = project().archive(NOW).unarchive(NOW);

        repository.update(active);

        ArgumentCaptor<ProjectEntity> captor = ArgumentCaptor.forClass(ProjectEntity.class);
        verify(mapper).updateById(captor.capture());
        assertEquals("active", captor.getValue().getStatus());
        assertNull(captor.getValue().getArchivedAt());
    }

    @Test
    void findsProjectById() {
        when(mapper.selectById(PROJECT_ID)).thenReturn(entity("archived"));

        Optional<Project> found = repository.findById(PROJECT_ID);

        assertTrue(found.isPresent());
        assertEquals(ProjectStatus.ARCHIVED, found.get().status());
        assertEquals(List.of(Cloud.ALIYUN, Cloud.CTYUN), found.get().clouds());
    }

    @Test
    void returnsEmptyForUnknownProject() {
        when(mapper.selectById(PROJECT_ID)).thenReturn(null);

        assertTrue(repository.findById(PROJECT_ID).isEmpty());
    }

    @Test
    void findsProjectsByIds() {
        when(mapper.selectList(any())).thenReturn(List.of(entity("active")));

        List<Project> found = repository.findByIds(List.of(PROJECT_ID));

        assertEquals(1, found.size());
        assertEquals(PROJECT_ID, found.get(0).id());
    }

    @Test
    void skipsQueryForEmptyIds() {
        assertTrue(repository.findByIds(List.of()).isEmpty());

        verify(mapper, never()).selectList(any(Wrapper.class));
    }
}
