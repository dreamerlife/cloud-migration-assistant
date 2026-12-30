package com.cma.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 项目角色上下文与客户数据范围 */
class ProjectRoleContextTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();

    @AfterEach
    void clear() {
        ProjectRoleContext.clear();
    }

    @Test
    void emptyByDefault() {
        assertNull(ProjectRoleContext.projectId());
        assertEquals(List.of(), ProjectRoleContext.roles());
        assertFalse(CustomerScope.isCustomer());
    }

    @Test
    void holdsProjectAndRole() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.ARCHITECT));

        assertEquals(PROJECT_ID, ProjectRoleContext.projectId());
        assertEquals(List.of(Role.ARCHITECT), ProjectRoleContext.roles());
        assertFalse(CustomerScope.isCustomer());
    }

    @Test
    void clearRemovesBoth() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.PM));
        ProjectRoleContext.clear();

        assertNull(ProjectRoleContext.projectId());
        assertEquals(List.of(), ProjectRoleContext.roles());
    }

    @Test
    void customerIsRestrictedToFrozenResults() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.CUSTOMER));

        assertTrue(CustomerScope.isCustomer());
        BizException e = assertThrows(BizException.class, CustomerScope::requireFrozen);
        assertEquals(40303, e.code());
    }

    @Test
    void otherRolesPassFrozenCheck() {
        for (Role role : new Role[] {Role.ENGINEER, Role.ARCHITECT, Role.PM}) {
            ProjectRoleContext.set(PROJECT_ID, List.of(role));
            assertDoesNotThrow(CustomerScope::requireFrozen);
        }
    }

    @Test
    void invalidCombinationsAreRejectedAndOrderingIsStable() {
        assertEquals(java.util.List.of(Role.ENGINEER, Role.ARCHITECT, Role.PM),
                Role.normalize(List.of(Role.PM, Role.ENGINEER, Role.ARCHITECT)));
        assertThrows(BizException.class, () -> Role.normalize(List.of(Role.PM, Role.CUSTOMER)));
        assertThrows(BizException.class, () -> Role.normalize(List.of(Role.PM, Role.PM)));
        assertThrows(BizException.class, () -> Role.normalize(java.util.Arrays.asList(Role.PM, null)));
        assertThrows(BizException.class, () -> Role.normalize(List.of()));
    }
}
