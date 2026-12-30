package com.cma.auth.app;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.auth.domain.LoginPolicy;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.RefreshTokenStore;
import com.cma.auth.domain.TokenPair;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.BizException;
import com.cma.common.FieldViolation;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 登录、刷新、退出与当前用户的用例编排 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID OTHER_TENANT_ID = UUID.randomUUID();
    private static final String EMAIL = "user@example.com";
    private static final String PASSWORD = "correct-horse";
    private static final String HASH = "$2a$10$hash";
    private static final String ACCESS_TOKEN = "access.jwt.token";
    private static final String REFRESH_TOKEN = "refresh-token";

    @Mock
    private UserAccountRepository repository;
    @Mock
    private PasswordVerifier passwordVerifier;
    @Mock
    private AccessTokenIssuer accessTokens;
    @Mock
    private RefreshTokenStore refreshTokens;
    @Mock
    private AuditService auditService;

    private AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService(repository, passwordVerifier, accessTokens, refreshTokens, new LoginPolicy(),
                auditService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AuthUser user(int failedAttempts, Instant lockedUntil) {
        return new AuthUser(USER_ID, TENANT_ID, EMAIL, "张三", HASH, failedAttempts, lockedUntil, null, false);
    }

    private void stubTokens() {
        when(accessTokens.issue(any(CmaPrincipal.class))).thenReturn(ACCESS_TOKEN);
        when(accessTokens.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokens.issue(USER_ID, TENANT_ID)).thenReturn(REFRESH_TOKEN);
    }

    @Test
    void loginIssuesTokensAndResetsFailures() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(2, null)));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(true);
        stubTokens();

        AuthService.LoginResult result = service.login(EMAIL, PASSWORD, null);

        assertEquals(new TokenPair(ACCESS_TOKEN, REFRESH_TOKEN, 900), result.tokens());
        assertEquals(USER_ID, result.user().id());
        verify(repository).resetFailures(USER_ID);
        verify(accessTokens).issue(new CmaPrincipal(USER_ID, TENANT_ID, EMAIL));
    }

    @Test
    void loginNormalizesEmail() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, null)));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(true);
        stubTokens();

        service.login("  User@Example.COM ", PASSWORD, null);

        verify(repository).findByEmail(EMAIL);
    }

    @Test
    void unknownEmailReturnsUnauthorized() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of());

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40101, e.code());
        assertEquals("邮箱或密码不正确", e.getMessage());
        verifyNoInteractions(passwordVerifier, accessTokens, refreshTokens);
    }

    @Test
    void wrongPasswordRecordsFailure() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, null)));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(false);

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40101, e.code());
        verify(repository).recordFailure(USER_ID, 1, null);
        verify(repository, never()).resetFailures(any());
    }

    @Test
    void fifthFailureLocksAccount() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(4, null)));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(false);

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40102, e.code());
        verify(repository).recordFailure(USER_ID, 0, NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void lockedAccountRejectsEvenCorrectPassword() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, NOW.plusSeconds(60))));

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40102, e.code());
        verifyNoInteractions(passwordVerifier, accessTokens, refreshTokens);
    }

    @Test
    void lockExpiredAllowsLogin() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, NOW.minusSeconds(1))));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(true);
        stubTokens();

        assertEquals(ACCESS_TOKEN, service.login(EMAIL, PASSWORD, null).tokens().accessToken());
    }

    @Test
    void accountWithoutPasswordCannotLogin() {
        AuthUser invited = new AuthUser(USER_ID, TENANT_ID, EMAIL, "客户", null, 0, null, null, false);
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(invited));

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40101, e.code());
        verifyNoInteractions(passwordVerifier);
        verify(repository).recordFailure(USER_ID, 1, null);
    }

    @Test
    void ambiguousEmailRequiresTenant() {
        AuthUser other = new AuthUser(UUID.randomUUID(), OTHER_TENANT_ID, EMAIL, "同名", HASH, 0, null, null, false);
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, null), other));

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, null));
        assertEquals(40001, e.code());
        List<?> violations = (List<?>) e.data();
        assertEquals(new FieldViolation("tenantId", "不能为空"), violations.get(0));
    }

    @Test
    void ambiguousEmailResolvesByTenant() {
        AuthUser other = new AuthUser(UUID.randomUUID(), OTHER_TENANT_ID, EMAIL, "同名", HASH, 0, null, null, false);
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, null), other));
        when(passwordVerifier.matches(PASSWORD, HASH)).thenReturn(true);
        stubTokens();

        assertEquals(TENANT_ID, service.login(EMAIL, PASSWORD, TENANT_ID).user().tenantId());
    }

    @Test
    void tenantMismatchReturnsUnauthorized() {
        when(repository.findByEmail(EMAIL)).thenReturn(List.of(user(0, null)));

        BizException e = assertThrows(BizException.class, () -> service.login(EMAIL, PASSWORD, OTHER_TENANT_ID));
        assertEquals(40101, e.code());
    }

    @Test
    void refreshRotatesTokens() {
        when(refreshTokens.consume("old-refresh")).thenReturn(Optional.of(new RefreshTokenStore.Session(USER_ID, TENANT_ID)));
        when(repository.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(0, null)));
        stubTokens();

        AuthService.LoginResult result = service.refresh("old-refresh");

        assertEquals(new TokenPair(ACCESS_TOKEN, REFRESH_TOKEN, 900), result.tokens());
        verify(refreshTokens).consume("old-refresh");
    }

    @Test
    void refreshWithUnknownTokenReturnsUnauthorized() {
        when(refreshTokens.consume("bad")).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class, () -> service.refresh("bad"));
        assertEquals(40101, e.code());
        verify(repository, never()).findById(any(), any());
    }

    @Test
    void refreshWithUnknownUserReturnsUnauthorized() {
        when(refreshTokens.consume(REFRESH_TOKEN)).thenReturn(Optional.of(new RefreshTokenStore.Session(USER_ID, TENANT_ID)));
        when(repository.findById(USER_ID, TENANT_ID)).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class, () -> service.refresh(REFRESH_TOKEN));
        assertEquals(40101, e.code());
    }

    @Test
    void refreshRejectedWhileLocked() {
        when(refreshTokens.consume(REFRESH_TOKEN)).thenReturn(Optional.of(new RefreshTokenStore.Session(USER_ID, TENANT_ID)));
        when(repository.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(0, NOW.plusSeconds(60))));

        BizException e = assertThrows(BizException.class, () -> service.refresh(REFRESH_TOKEN));
        assertEquals(40102, e.code());
        verify(refreshTokens, never()).issue(any(), any());
    }

    @Test
    void logoutRevokesRefreshToken() {
        service.logout(REFRESH_TOKEN);

        verify(refreshTokens).revoke(REFRESH_TOKEN);
    }

    @Test
    void currentUserReturnsAccount() {
        when(repository.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(0, null)));

        assertEquals(EMAIL, service.currentUser(new CmaPrincipal(USER_ID, TENANT_ID, EMAIL)).email());
    }

    @Test
    void currentUserUnknownReturnsUnauthorized() {
        when(repository.findById(USER_ID, TENANT_ID)).thenReturn(Optional.empty());

        BizException e = assertThrows(BizException.class,
                () -> service.currentUser(new CmaPrincipal(USER_ID, TENANT_ID, EMAIL)));
        assertEquals(40101, e.code());
        verify(repository).findById(eq(USER_ID), eq(TENANT_ID));
    }

    @Test
    void loginWithBlankEmailFindsNothing() {
        when(repository.findByEmail(anyString())).thenReturn(List.of());

        assertThrows(BizException.class, () -> service.login(null, PASSWORD, null));
    }
}
