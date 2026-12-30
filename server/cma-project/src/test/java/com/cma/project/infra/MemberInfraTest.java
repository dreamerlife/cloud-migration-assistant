package com.cma.project.infra;

import com.cma.common.Invitation;
import com.cma.common.Role;
import com.cma.common.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 成员、账号与邀请仓储：SQL 参数与行映射 */
@ExtendWith(MockitoExtension.class)
class MemberInfraTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID INVITATION_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private MemberMapper memberMapper;
    @Mock
    private InvitedAccountMapper accountMapper;
    @Mock
    private InvitationMapper invitationMapper;

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static MemberRow memberRow(String role, String passwordHash) {
        MemberRow row = new MemberRow();
        row.setUserId(USER_ID);
        row.setRoles(new String[]{role});
        row.setEmail("user@example.com");
        row.setName("user");
        row.setPasswordHash(passwordHash);
        return row;
    }

    @Test
    void mapsMemberRows() {
        when(memberMapper.selectMembers(PROJECT_ID))
                .thenReturn(List.of(memberRow("CUSTOMER", null), memberRow("PM", "$2a$10$hash")));

        var members = new MyBatisProjectMemberRepository(memberMapper).findByProject(PROJECT_ID);

        assertEquals(2, members.size());
        assertEquals(List.of(Role.CUSTOMER), members.get(0).roles());
        assertFalse(members.get(0).activated(), "未设置密码的客户");
        assertTrue(members.get(1).activated());
    }

    @Test
    void updatesAndRemovesMembers() {
        MyBatisProjectMemberRepository repository = new MyBatisProjectMemberRepository(memberMapper);

        repository.updateRoles(PROJECT_ID, USER_ID, List.of(Role.ARCHITECT));
        repository.remove(PROJECT_ID, USER_ID);

        verify(memberMapper).updateRoles(PROJECT_ID, USER_ID, new String[]{"ARCHITECT"});
        verify(memberMapper).deleteMember(PROJECT_ID, USER_ID);
    }

    @Test
    void countsMembersByRole() {
        when(memberMapper.countByRole(PROJECT_ID, "PM")).thenReturn(2L);

        assertEquals(2L, new MyBatisProjectMemberRepository(memberMapper).countByRole(PROJECT_ID, Role.PM));
    }

    @Test
    void findsAccountByEmail() {
        AccountRow row = new AccountRow();
        row.setId(USER_ID);
        row.setEmail("user@example.com");
        row.setName("user");
        row.setPasswordHash(null);
        when(accountMapper.selectByEmail(TENANT_ID, "user@example.com")).thenReturn(List.of(row));

        Optional<com.cma.project.domain.InvitedAccountRepository.InvitedAccount> account =
                new MyBatisInvitedAccountRepository(accountMapper).findByEmail(TENANT_ID, "user@example.com");

        assertTrue(account.isPresent());
        assertFalse(account.get().activated());
    }

    @Test
    void createsAccountWithGeneratedId() {
        UUID id = new MyBatisInvitedAccountRepository(accountMapper).create(TENANT_ID, "new@example.com", "new");

        verify(accountMapper).insertAccount(eq(id), eq(TENANT_ID), eq("new@example.com"), eq("new"));
    }

    @Test
    void insertsInvitationWithCreatorFromContext() {
        TenantContext.set(TENANT_ID.toString(), USER_ID.toString());
        Invitation invitation = new Invitation(INVITATION_ID, TENANT_ID, PROJECT_ID, USER_ID, "user@example.com",
                Role.CUSTOMER, NOW, null);

        new MyBatisInvitationRepository(invitationMapper).insert(invitation, "hash");

        verify(invitationMapper).insertInvitation(INVITATION_ID, TENANT_ID, PROJECT_ID, USER_ID, "hash", "CUSTOMER",
                NOW, USER_ID);
    }

    @Test
    void findsInvitationByTokenHash() {
        InvitationRow row = new InvitationRow();
        row.setId(INVITATION_ID);
        row.setTenantId(TENANT_ID);
        row.setProjectId(PROJECT_ID);
        row.setUserId(USER_ID);
        row.setRole("CUSTOMER");
        row.setExpiresAt(NOW);
        row.setEmail("user@example.com");
        when(invitationMapper.selectByTokenHash("hash")).thenReturn(List.of(row));

        Optional<Invitation> found = new MyBatisInvitationRepository(invitationMapper).findByTokenHash("hash");

        assertTrue(found.isPresent());
        assertEquals(Role.CUSTOMER, found.get().role());
        assertEquals("user@example.com", found.get().email());
    }

    @Test
    void marksInvitationAccepted() {
        new MyBatisInvitationRepository(invitationMapper).markAccepted(TENANT_ID, USER_ID, INVITATION_ID, NOW);

        verify(invitationMapper).markAccepted(TENANT_ID, USER_ID, INVITATION_ID, NOW);
    }

    @Test
    void returnsEmptyForUnknownToken() {
        when(invitationMapper.selectByTokenHash(any())).thenReturn(List.of());

        assertTrue(new MyBatisInvitationRepository(invitationMapper).findByTokenHash("hash").isEmpty());
    }
}
