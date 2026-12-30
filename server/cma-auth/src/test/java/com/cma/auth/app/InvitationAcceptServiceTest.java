package com.cma.auth.app;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.AccountActivation;
import com.cma.auth.domain.AccountActivationRepository;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.RefreshTokenStore;
import com.cma.auth.domain.TokenPair;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
import com.cma.common.Invitation;
import com.cma.common.InvitationRepository;
import com.cma.common.Role;
import com.cma.common.TokenDigests;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 接受邀请：校验令牌、设置密码、标记已接受并直接登录 */
@ExtendWith(MockitoExtension.class)
class InvitationAcceptServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID INVITATION_ID = UUID.randomUUID();
    private static final UUID ACTIVATION_ID = UUID.randomUUID();
    private static final String TOKEN = "invitation-token";
    private static final String PASSWORD = "correct-horse";

    @Mock
    private InvitationRepository invitations;
    @Mock
    private AccountActivationRepository activations;
    @Mock
    private UserAccountRepository accounts;
    @Mock
    private PasswordVerifier passwordVerifier;
    @Mock
    private AccessTokenIssuer accessTokens;
    @Mock
    private RefreshTokenStore refreshTokens;
    @Mock
    private AuditService auditService;

    private InvitationAcceptService service;

    @BeforeEach
    void setUp() {
        service = new InvitationAcceptService(invitations, activations, accounts, passwordVerifier, accessTokens,
                refreshTokens, auditService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Invitation invitation(Instant expiresAt, Instant acceptedAt) {
        return new Invitation(INVITATION_ID, TENANT_ID, PROJECT_ID, USER_ID, "customer@example.com", Role.CUSTOMER,
                expiresAt, acceptedAt);
    }

    private static AuthUser user() {
        return new AuthUser(USER_ID, TENANT_ID, "customer@example.com", "customer", null, 0, null, null, true);
    }

    private static AccountActivation activation(Instant expiresAt, Instant acceptedAt, Instant revokedAt) {
        return new AccountActivation(ACTIVATION_ID, TENANT_ID, USER_ID, "engineer@example.com",
                expiresAt, acceptedAt, revokedAt);
    }

    private static AuthUser serviceAccount() {
        return new AuthUser(USER_ID, TENANT_ID, "engineer@example.com", "engineer", null, 0, null, null, false);
    }

    @Test
    void setsPasswordAndIssuesTokens() {
        when(invitations.findByTokenHash(TokenDigests.sha256Hex(TOKEN)))
                .thenReturn(Optional.of(invitation(NOW.plusSeconds(3600), null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user()));
        when(invitations.markAccepted(TENANT_ID, USER_ID, INVITATION_ID, NOW)).thenReturn(1);
        when(passwordVerifier.encode(PASSWORD)).thenReturn("$2a$10$hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash")).thenReturn(true);
        when(accessTokens.issue(any())).thenReturn("access.jwt");
        when(accessTokens.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokens.issue(USER_ID, TENANT_ID)).thenReturn("refresh-token");

        AuthService.LoginResult result = service.accept(TOKEN, PASSWORD);

        verify(accounts).setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash");
        verify(invitations).markAccepted(TENANT_ID, USER_ID, INVITATION_ID, NOW);
        assertEquals("access.jwt", result.tokens().accessToken());
        assertEquals("refresh-token", result.tokens().refreshToken());
        assertEquals(900L, result.tokens().expiresInSeconds());
        assertEquals("$2a$10$hash", result.user().passwordHash());
    }

    @Test
    void rejectsUnknownToken() {
        when(invitations.findByTokenHash(anyString())).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));

        assertEquals(40001, e.code());
        verify(accounts, never()).setPasswordHash(any(), any(), anyString());
    }

    @Test
    void rejectsExpiredToken() {
        when(invitations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(invitation(NOW.minusSeconds(1), null)));

        BizException e = assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));

        assertEquals(40001, e.code());
    }

    @Test
    void rejectsAlreadyAcceptedToken() {
        when(invitations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(invitation(NOW.plusSeconds(3600), NOW.minusSeconds(1))));

        BizException e = assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));

        assertEquals(40001, e.code());
    }

    @Test
    void rejectsShortPassword() {
        BizException e = assertThrows(BizException.class, () -> service.accept(TOKEN, "1234567"));

        assertEquals(40001, e.code());
        verify(invitations, never()).findByTokenHash(anyString());
    }

    @Test
    void rejectsMissingAccount() {
        when(invitations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(invitation(NOW.plusSeconds(3600), null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));

        assertEquals(40001, e.code());
    }

    @Test
    void tokenPairCarriesTtl() {
        when(invitations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(invitation(NOW.plusSeconds(3600), null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user()));
        when(invitations.markAccepted(TENANT_ID, USER_ID, INVITATION_ID, NOW)).thenReturn(1);
        when(passwordVerifier.encode(PASSWORD)).thenReturn("$2a$10$hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash")).thenReturn(true);
        when(accessTokens.issue(any())).thenReturn("access.jwt");
        when(accessTokens.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokens.issue(USER_ID, TENANT_ID)).thenReturn("refresh-token");

        TokenPair tokens = service.accept(TOKEN, PASSWORD).tokens();

        assertEquals(new TokenPair("access.jwt", "refresh-token", 900L), tokens);
    }

    @Test
    void acceptsAccountActivationTokenAndWritesAudit() {
        when(invitations.findByTokenHash(TokenDigests.sha256Hex(TOKEN))).thenReturn(Optional.empty());
        when(activations.findByTokenHash(TokenDigests.sha256Hex(TOKEN)))
                .thenReturn(Optional.of(activation(NOW.plusSeconds(3600), null, null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(serviceAccount()));
        when(passwordVerifier.encode(PASSWORD)).thenReturn("$2a$10$hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash")).thenReturn(true);
        when(activations.markAccepted(TENANT_ID, USER_ID, ACTIVATION_ID, NOW)).thenReturn(1);
        when(accessTokens.issue(any())).thenReturn("access.jwt");
        when(accessTokens.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokens.issue(USER_ID, TENANT_ID)).thenReturn("refresh-token");

        AuthService.LoginResult result = service.accept(TOKEN, PASSWORD);

        verify(accounts).setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash");
        verify(activations).markAccepted(TENANT_ID, USER_ID, ACTIVATION_ID, NOW);
        verify(auditService).record(TENANT_ID, USER_ID, null, AuditActions.ACCOUNT_ACTIVATED,
                "engineer@example.com", java.util.Map.of("adminLevel", "NONE"));
        assertEquals("access.jwt", result.tokens().accessToken());
        assertEquals(null, result.user().adminLevel());
    }

    @Test
    void acceptsTenantAdminActivationAndKeepsAdminLevel() {
        when(invitations.findByTokenHash(anyString())).thenReturn(Optional.empty());
        when(activations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(activation(NOW.plusSeconds(3600), null, null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(
                new AuthUser(USER_ID, TENANT_ID, "admin@example.com", "admin", null, 0, null,
                        AdminLevel.TENANT_ADMIN, false)));
        when(passwordVerifier.encode(PASSWORD)).thenReturn("$2a$10$hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash")).thenReturn(true);
        when(activations.markAccepted(TENANT_ID, USER_ID, ACTIVATION_ID, NOW)).thenReturn(1);
        when(accessTokens.issue(any())).thenReturn("access.jwt");
        when(accessTokens.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokens.issue(USER_ID, TENANT_ID)).thenReturn("refresh-token");

        AuthService.LoginResult result = service.accept(TOKEN, PASSWORD);

        assertEquals(AdminLevel.TENANT_ADMIN, result.user().adminLevel());
    }

    @Test
    void rejectsRevokedOrAcceptedOrExpiredActivationToken() {
        when(invitations.findByTokenHash(anyString())).thenReturn(Optional.empty());
        when(activations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(activation(NOW.plusSeconds(3600), null, NOW.minusSeconds(1))));
        assertEquals(40001, assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD)).code());

        when(activations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(activation(NOW.plusSeconds(3600), NOW.minusSeconds(1), null)));
        assertEquals(40001, assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD)).code());

        when(activations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(activation(NOW.minusSeconds(1), null, null)));
        assertEquals(40001, assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD)).code());
        verify(accounts, never()).setPasswordHash(any(), any(), anyString());
    }

    @Test
    void rejectsActivationForAlreadyActivatedAccountOrConsumedToken() {
        when(invitations.findByTokenHash(anyString())).thenReturn(Optional.empty());
        when(activations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(activation(NOW.plusSeconds(3600), null, null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(
                new AuthUser(USER_ID, TENANT_ID, "engineer@example.com", "engineer", "$2a$10$old", 0, null, null, false)));
        assertEquals(40001, assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD)).code());
        verify(accounts, never()).setPasswordHash(any(), any(), anyString());

        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(serviceAccount()));
        when(passwordVerifier.encode(PASSWORD)).thenReturn("$2a$10$hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "$2a$10$hash")).thenReturn(true);
        when(activations.markAccepted(TENANT_ID, USER_ID, ACTIVATION_ID, NOW)).thenReturn(0);
        assertEquals(40001, assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD)).code());
    }

    @Test
    void concurrentPasswordUpdateOrInvalidSourceCannotIssueTokens() {
        when(invitations.findByTokenHash(anyString()))
                .thenReturn(Optional.of(invitation(NOW.plusSeconds(60), null)));
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(serviceAccount())).thenReturn(Optional.of(user()));
        assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));
        verify(accounts, never()).setPasswordHash(any(), any(), anyString());
        when(passwordVerifier.encode(PASSWORD)).thenReturn("hash");
        when(accounts.setPasswordHash(USER_ID, TENANT_ID, "hash")).thenReturn(false);
        assertThrows(BizException.class, () -> service.accept(TOKEN, PASSWORD));
        verify(accessTokens, never()).issue(any());
    }
}
