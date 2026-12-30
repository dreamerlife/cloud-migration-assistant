package com.cma.project.api;

import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.project.app.MemberService;
import com.cma.project.domain.ProjectMember;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 成员接口：参数透传与响应映射 */
@ExtendWith(MockitoExtension.class)
class MemberControllerTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    private record TestPrincipal(UUID userId, UUID tenantId) implements TenantAware {}

    private final TenantAware principal = new TestPrincipal(USER_ID, TENANT_ID);

    @Mock
    private MemberService memberService;

    private MemberController controller;

    @BeforeEach
    void setUp() {
        controller = new MemberController(memberService);
    }

    private static ProjectMember member() {
        return new ProjectMember(USER_ID, "user@example.com", "user", List.of(Role.CUSTOMER), false, false);
    }

    @Test
    void listsMembers() {
        when(memberService.list(PROJECT_ID)).thenReturn(List.of(member()));

        var data = controller.list(PROJECT_ID).data();

        assertEquals(1, data.size());
        assertEquals("user@example.com", data.get(0).email());
        assertFalse(data.get(0).activated());
    }

    @Test
    void invitesMember() {
        when(memberService.invite(PROJECT_ID, "user@example.com", List.of(Role.CUSTOMER), principal))
                .thenReturn(new MemberService.InviteResult(member(), "https://console/invitations/t", true));

        var data = controller.invite(PROJECT_ID, principal,
                new MemberDtos.InviteRequest("user@example.com", List.of(Role.CUSTOMER))).data();

        assertEquals(List.of(Role.CUSTOMER), data.member().roles());
        assertEquals("https://console/invitations/t", data.inviteUrl());
        assertTrue(data.mailSent());
    }

    @Test
    void updatesRole() {
        when(memberService.changeRoles(PROJECT_ID, USER_ID, List.of(Role.ARCHITECT)))
                .thenReturn(new ProjectMember(USER_ID, "user@example.com", "user", List.of(Role.ARCHITECT), true, true));

        var data = controller.updateRoles(PROJECT_ID, USER_ID,
                new MemberDtos.UpdateRolesRequest(List.of(Role.ARCHITECT))).data();

        assertEquals(List.of(Role.ARCHITECT), data.roles());
    }

    @Test
    void removesMember() {
        var res = controller.remove(PROJECT_ID, USER_ID);

        assertEquals(0, res.code());
        verify(memberService).remove(PROJECT_ID, USER_ID);
    }
}
