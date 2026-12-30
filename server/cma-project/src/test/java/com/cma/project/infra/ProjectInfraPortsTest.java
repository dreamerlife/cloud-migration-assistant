package com.cma.project.infra;

import com.cma.common.ProjectStatus;
import com.cma.common.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 项目状态解析、成员写入与采集任务停止 */
@ExtendWith(MockitoExtension.class)
class ProjectInfraPortsTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private ProjectMapper projectMapper;
    @Mock
    private MemberMapper memberMapper;
    @Mock
    private CollectTaskStopMapper taskStopMapper;

    @Test
    void resolvesArchivedStatus() {
        ProjectEntity entity = new ProjectEntity();
        entity.setStatus("archived");
        when(projectMapper.selectOne(any())).thenReturn(entity);

        assertEquals(Optional.of(ProjectStatus.ARCHIVED),
                new MyBatisProjectStatusResolver(projectMapper).resolve(PROJECT_ID));
    }

    @Test
    void returnsEmptyWhenProjectMissing() {
        when(projectMapper.selectOne(any())).thenReturn(null);

        assertTrue(new MyBatisProjectStatusResolver(projectMapper).resolve(PROJECT_ID).isEmpty());
    }

    @Test
    void addsMemberWithRoleName() {
        new MyBatisProjectMemberRepository(memberMapper).add(PROJECT_ID, TENANT_ID, USER_ID, List.of(Role.PM));

        verify(memberMapper).insertMember(PROJECT_ID, TENANT_ID, USER_ID, new String[]{"PM"});
    }

    @Test
    void listsProjectIdsOfUser() {
        when(memberMapper.selectProjectIdsByUser(USER_ID)).thenReturn(List.of(PROJECT_ID));

        assertEquals(List.of(PROJECT_ID),
                new MyBatisProjectMemberRepository(memberMapper).findProjectIdsByUser(USER_ID));
    }

    @Test
    void stopsActiveTasksAndReturnsCount() {
        when(taskStopMapper.stopActiveTasks(PROJECT_ID)).thenReturn(3);

        assertEquals(3, new MyBatisActiveTaskStopper(taskStopMapper).stopActiveTasks(PROJECT_ID));
    }
}
