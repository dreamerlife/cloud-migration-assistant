package com.cma.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 客户角色数据范围（PRD 2.1）：客户仅能查看已定版结果 */
class CustomerScopeTest {

    @AfterEach
    void clear() {
        ProjectRoleContext.clear();
    }

    @Test
    void rejectsCustomerOnUnfrozenData() {
        ProjectRoleContext.set(UUID.randomUUID(), List.of(Role.CUSTOMER));

        BizException e = assertThrows(BizException.class, CustomerScope::requireFrozen);

        assertEquals(40303, e.code());
        assertTrue(CustomerScope.isCustomer());
    }

    @Test
    void allowsOtherRoles() {
        ProjectRoleContext.set(UUID.randomUUID(), List.of(Role.ENGINEER));

        assertDoesNotThrow(CustomerScope::requireFrozen);
        assertFalse(CustomerScope.isCustomer());
    }

    @Test
    void allowsWhenNoProjectRole() {
        assertDoesNotThrow(CustomerScope::requireFrozen);
        assertFalse(CustomerScope.isCustomer());
    }
}
