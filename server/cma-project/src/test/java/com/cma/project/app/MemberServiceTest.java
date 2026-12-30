package com.cma.project.app;

import com.cma.common.BizException;
import com.cma.common.Invitation;
import com.cma.common.InvitationRepository;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.platform.audit.AuditService;
import com.cma.platform.mail.MailProperties;
import com.cma.platform.mail.MailSender;
import com.cma.project.domain.InvitedAccountRepository;
import com.cma.project.domain.ProjectMember;
import com.cma.project.domain.ProjectMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 成员用例：账号邀请、邮箱邀请客户、修改角色、移除 */
@ExtendWith(MockitoExtension.class)
class MemberServiceTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID INVITER_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private record TestPrincipal(UUID userId, UUID tenantId) implements TenantAware {}

    private final TenantAware inviter = new TestPrincipal(INVITER_ID, TENANT_ID);

    @Mock
    private ProjectMemberRepository members;
    @Mock
    private InvitedAccountRepository accounts;
    @Mock
    private InvitationRepository invitations;
    @Mock
    private ProjectRoleResolver roleResolver;
    @Mock
    private MailSender mailSender;
    @Mock
    private AuditService auditService;

    private MemberService service;

    @BeforeEach
    void setUp() {
        service = new MemberService(members, accounts, invitations, roleResolver, mailSender,
                new MailProperties(true, "noreply@example.com", "https://console.example.com"), auditService,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ProjectMember member(Role role, boolean activated) {
        return new ProjectMember(USER_ID, "user@example.com", "user", role, activated, activated);
    }

    @Test
    void listsMembers() {
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(member(Role.PM, true)));

        List<ProjectMember> items = service.list(PROJECT_ID);

        assertEquals(1, items.size());
        assertEquals(Role.PM, items.get(0).role());
    }

    @Test
    void invitesExistingAccountWithoutInvitationToken() {
        when(members.canServe(TENANT_ID, USER_ID)).thenReturn(true);
        when(accounts.findByEmail(TENANT_ID, "user@example.com"))
                .thenReturn(Optional.of(new InvitedAccountRepository.InvitedAccount(USER_ID, "user@example.com",
                        "user", true)));
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.empty());
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(member(Role.ENGINEER, true)));

        when(mailSender.send(eq("user@example.com"), anyString(), anyString())).thenReturn(true);
        MemberService.InviteResult result = service.invite(PROJECT_ID, " User@Example.com ", Role.ENGINEER, inviter);

        verify(members).add(PROJECT_ID, TENANT_ID, USER_ID, Role.ENGINEER);
        verify(invitations, never()).insert(any(), anyString());
        assertNull(result.inviteUrl(), "账号邀请不需要设置密码链接");
        assertTrue(result.mailSent());
        assertEquals(Role.ENGINEER, result.member().role());
    }

    @Test
    void invitesNewCustomerByEmail() {
        when(accounts.findByEmail(TENANT_ID, "customer@example.com")).thenReturn(Optional.empty());
        when(accounts.create(TENANT_ID, "customer@example.com", "customer")).thenReturn(USER_ID);
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.empty());
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(member(Role.CUSTOMER, false)));

        MemberService.InviteResult result = service.invite(PROJECT_ID, "customer@example.com", Role.CUSTOMER, inviter);

        verify(members).add(PROJECT_ID, TENANT_ID, USER_ID, Role.CUSTOMER);
        ArgumentCaptor<Invitation> captor = ArgumentCaptor.forClass(Invitation.class);
        verify(invitations).insert(captor.capture(), anyString());
        assertEquals(NOW.plusSeconds(7 * 24 * 3600L), captor.getValue().expiresAt());
        assertEquals(USER_ID, captor.getValue().userId());
        assertNotNull(result.inviteUrl());
        assertTrue(result.inviteUrl().startsWith("https://console.example.com/invitations/"));
        assertFalse(result.member().activated());
        verify(mailSender).send(eq("customer@example.com"), anyString(), anyString());
    }

    @Test
    void keepsInvitationWhenMailFails() {
        when(accounts.findByEmail(TENANT_ID, "customer@example.com")).thenReturn(Optional.empty());
        when(accounts.create(TENANT_ID, "customer@example.com", "customer")).thenReturn(USER_ID);
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.empty());
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(member(Role.CUSTOMER, false)));
        doThrow(new IllegalStateException("smtp down"))
                .when(mailSender).send(anyString(), anyString(), anyString());

        MemberService.InviteResult result = service.invite(PROJECT_ID, "customer@example.com", Role.CUSTOMER, inviter);

        assertFalse(result.mailSent(), "邮件失败不影响成员创建");
        assertNotNull(result.inviteUrl(), "邀请链接仍返回，便于手工转发");
        verify(members).add(PROJECT_ID, TENANT_ID, USER_ID, Role.CUSTOMER);
    }

    @Test
    void rejectsInvitingExistingMember() {
        when(accounts.findByEmail(TENANT_ID, "user@example.com"))
                .thenReturn(Optional.of(new InvitedAccountRepository.InvitedAccount(USER_ID, "user@example.com",
                        "user", true)));
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.ENGINEER));

        BizException e = assertThrows(BizException.class,
                () -> service.invite(PROJECT_ID, "user@example.com", Role.ARCHITECT, inviter));

        assertEquals(40901, e.code());
        verify(members, never()).add(any(), any(), any(), any());
    }

    @Test
    void rejectsInvitingNewAccountWithServiceRole() {
        when(accounts.findByEmail(TENANT_ID, "new@example.com")).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class,
                () -> service.invite(PROJECT_ID, "new@example.com", Role.ENGINEER, inviter));

        assertEquals(40001, e.code());
        verify(accounts, never()).create(any(), any(), any());
    }

    @Test
    void rejectsInvalidEmail() {
        assertThrows(BizException.class, () -> service.invite(PROJECT_ID, "not-an-email", Role.CUSTOMER, inviter));
        assertThrows(BizException.class, () -> service.invite(PROJECT_ID, null, Role.CUSTOMER, inviter));
    }

    @Test
    void rejectsMissingRole() {
        BizException e = assertThrows(BizException.class,
                () -> service.invite(PROJECT_ID, "user@example.com", null, inviter));

        assertEquals(40001, e.code());
    }

    @Test
    void changesRole() {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.ENGINEER));
        when(members.countByRole(PROJECT_ID, Role.PM)).thenReturn(1L);
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(member(Role.ARCHITECT, true)));

        ProjectMember updated = service.changeRole(PROJECT_ID, USER_ID, Role.ARCHITECT);

        verify(members).updateRole(PROJECT_ID, USER_ID, Role.ARCHITECT);
        assertEquals(Role.ARCHITECT, updated.role());
    }

    @Test
    void rejectsDemotingLastProjectManager() {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.PM));
        when(members.countByRole(PROJECT_ID, Role.PM)).thenReturn(1L);

        BizException e = assertThrows(BizException.class,
                () -> service.changeRole(PROJECT_ID, USER_ID, Role.ENGINEER));

        assertEquals(40901, e.code());
        verify(members, never()).updateRole(any(), any(), any());
    }

    @Test
    void rejectsChangingRoleOfNonMember() {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class,
                () -> service.changeRole(PROJECT_ID, USER_ID, Role.ENGINEER));

        assertEquals(40401, e.code());
    }

    @Test
    void removesMember() {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.ENGINEER));
        when(members.countByRole(PROJECT_ID, Role.PM)).thenReturn(1L);

        service.remove(PROJECT_ID, USER_ID);

        verify(members).remove(PROJECT_ID, USER_ID);
    }

    @Test
    void rejectsRemovingLastProjectManager() {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.PM));
        when(members.countByRole(PROJECT_ID, Role.PM)).thenReturn(1L);

        BizException e = assertThrows(BizException.class, () -> service.remove(PROJECT_ID, USER_ID));

        assertEquals(40901, e.code());
        verify(members, never()).remove(any(), any());
    }

    @Test
    void cannotInviteOrPromoteCustomerToServiceRole() {
        when(accounts.findByEmail(TENANT_ID, "user@example.com"))
                .thenReturn(Optional.of(new InvitedAccountRepository.InvitedAccount(USER_ID, "user@example.com",
                        "user", true)));
        for (Role role : List.of(Role.ENGINEER, Role.ARCHITECT, Role.PM)) {
            assertThrows(BizException.class, () -> service.invite(PROJECT_ID, "user@example.com", role, inviter));
        }
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(Optional.of(Role.CUSTOMER));
        when(members.findByProject(PROJECT_ID)).thenReturn(List.of(
                new ProjectMember(USER_ID, "user@example.com", "客户", Role.CUSTOMER, true, false)));
        assertThrows(BizException.class, () -> service.changeRole(PROJECT_ID, USER_ID, Role.PM));
        verify(members, never()).add(any(), any(), any(), any());
        verify(members, never()).updateRole(any(), any(), any());
    }
}
