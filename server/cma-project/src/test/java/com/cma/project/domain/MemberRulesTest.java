package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.Role;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 成员规则：项目至少保留一名项目经理 */
class MemberRulesTest {

    @Test
    void allowsDemotingPmWhenAnotherPmRemains() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(List.of(Role.PM), List.of(Role.ENGINEER), 2));
    }

    @Test
    void rejectsDemotingLastPm() {
        BizException e = assertThrows(BizException.class,
                () -> MemberRules.requireProjectManagerRemains(List.of(Role.PM), List.of(Role.ENGINEER), 1));

        assertEquals(40901, e.code());
    }

    @Test
    void rejectsRemovingLastPm() {
        BizException e = assertThrows(BizException.class,
                () -> MemberRules.requireProjectManagerRemains(List.of(Role.PM), List.of(), 1));

        assertEquals(40901, e.code());
    }

    @Test
    void allowsChangingNonPmRoles() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(List.of(Role.ENGINEER), List.of(), 1));
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(List.of(Role.CUSTOMER), List.of(Role.ARCHITECT), 1));
    }

    @Test
    void allowsKeepingPmRole() {
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(List.of(Role.PM), List.of(Role.PM), 1));
    }

    @Test
    void countsManagersByMembershipNotByExactRoleSet() {
        List<Role> current = List.of(Role.ENGINEER, Role.PM);
        assertThrows(BizException.class,
                () -> MemberRules.requireProjectManagerRemains(current, List.of(Role.ENGINEER), 1));
        assertDoesNotThrow(() -> MemberRules.requireProjectManagerRemains(current, List.of(Role.PM), 1));
    }
}
