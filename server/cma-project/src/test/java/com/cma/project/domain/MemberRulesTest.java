package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 成员规则：项目至少保留一名项目经理 */
class MemberRulesTest {

    @Test
    void allowsDemotingPmWhenAnotherPmRemains() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(Role.PM, Role.ENGINEER, 2));
    }

    @Test
    void rejectsDemotingLastPm() {
        BizException e = assertThrows(BizException.class,
                () -> MemberRules.requireProjectManagerRemains(Role.PM, Role.ENGINEER, 1));

        assertEquals(40901, e.code());
    }

    @Test
    void rejectsRemovingLastPm() {
        BizException e = assertThrows(BizException.class,
                () -> MemberRules.requireProjectManagerRemains(Role.PM, null, 1));

        assertEquals(40901, e.code());
    }

    @Test
    void allowsChangingNonPmRoles() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(Role.ENGINEER, null, 1));
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(Role.CUSTOMER, Role.ARCHITECT, 1));
    }

    @Test
    void allowsKeepingPmRole() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(Role.PM, Role.PM, 1));
    }
}
