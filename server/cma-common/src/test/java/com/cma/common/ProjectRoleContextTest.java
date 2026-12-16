package com.cma.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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
        assertNull(ProjectRoleContext.role());
        assertFalse(CustomerScope.isCustomer());
    }

    @Test
    void holdsProjectAndRole() {
        ProjectRoleContext.set(PROJECT_ID, Role.ARCHITECT);

        assertEquals(PROJECT_ID, ProjectRoleContext.projectId());
        assertEquals(Role.ARCHITECT, ProjectRoleContext.role());
        assertFalse(CustomerScope.isCustomer());
    }

    @Test
    void clearRemovesBoth() {
        ProjectRoleContext.set(PROJECT_ID, Role.PM);
        ProjectRoleContext.clear();

        assertNull(ProjectRoleContext.projectId());
        assertNull(ProjectRoleContext.role());
    }

    @Test
    void customerIsRestrictedToFrozenResults() {
        ProjectRoleContext.set(PROJECT_ID, Role.CUSTOMER);

        assertTrue(CustomerScope.isCustomer());
        BizException e = assertThrows(BizException.class, CustomerScope::requireFrozen);
        assertEquals(40303, e.code());
    }

    @Test
    void otherRolesPassFrozenCheck() {
        for (Role role : new Role[] {Role.ENGINEER, Role.ARCHITECT, Role.PM}) {
            ProjectRoleContext.set(PROJECT_ID, role);
            assertDoesNotThrow(CustomerScope::requireFrozen);
        }
    }
}
