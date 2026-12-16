package com.cma.project.infra;

import com.cma.common.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** 成员角色解析 */
@ExtendWith(MockitoExtension.class)
class MyBatisProjectRoleResolverTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private MemberRoleMapper mapper;

    @Test
    void resolvesRole() {
        when(mapper.selectRole(PROJECT_ID, USER_ID)).thenReturn(List.of("ARCHITECT"));

        Optional<Role> role = new MyBatisProjectRoleResolver(mapper).resolve(PROJECT_ID, USER_ID);

        assertEquals(Optional.of(Role.ARCHITECT), role);
    }

    @Test
    void returnsEmptyForNonMember() {
        when(mapper.selectRole(PROJECT_ID, USER_ID)).thenReturn(List.of());

        assertTrue(new MyBatisProjectRoleResolver(mapper).resolve(PROJECT_ID, USER_ID).isEmpty());
    }

    @Test
    void rejectsUnknownRoleValue() {
        when(mapper.selectRole(PROJECT_ID, USER_ID)).thenReturn(List.of("SUPER_ADMIN"));

        assertThrows(IllegalArgumentException.class,
                () -> new MyBatisProjectRoleResolver(mapper).resolve(PROJECT_ID, USER_ID));
    }
}
