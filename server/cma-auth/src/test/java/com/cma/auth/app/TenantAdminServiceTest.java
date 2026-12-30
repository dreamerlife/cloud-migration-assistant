package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 租户管理员：本租户开通服务方账号、重发激活、重复邮箱与跨租户隔离 */
@ExtendWith(MockitoExtension.class)
class TenantAdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();

    @Mock
    private AdminAccountRepository accounts;
    @Mock
    private AccountActivationService activations;
    @Mock
    private AuditService audit;

    private TenantAdminService service;

    @BeforeEach
    void setUp() {
        service = new TenantAdminService(accounts, activations, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsServiceAccountInActorTenantAndAudits() {
        when(accounts.findByEmail(TENANT, "engineer@example.com")).thenReturn(Optional.empty());
        when(accounts.insert(any(), isNull())).thenReturn(true);
        when(activations.issueAndSend(any(), any(), eq("engineer@example.com"), eq("交付工程师"), eq(ACTOR)))
                .thenReturn(new AccountActivationService.Delivery("https://console/invitations/t", true));

        TenantAdminService.CreatedAccount created = service.createServiceAccount(TENANT, ACTOR,
                " Engineer@Example.com ", "交付工程师");

        assertEquals(TENANT, created.account().tenantId());
        assertEquals("engineer@example.com", created.account().email());
        assertEquals(null, created.account().adminLevel());
        assertFalse(created.account().activated());
        assertEquals("https://console/invitations/t", created.activationUrl());
        assertTrue(created.mailSent());
        verify(audit).record(eq(TENANT), eq(ACTOR), isNull(), eq(AuditActions.ACCOUNT_CREATE),
                eq(created.account().id().toString()), any());
    }

    @Test
    void createRejectsDuplicateEmailAndInvalidInput() {
        assertThrows(BizException.class, () -> service.createServiceAccount(TENANT, ACTOR, "bad", "名"));
        verify(accounts, never()).insert(any(), any());

        when(accounts.findByEmail(TENANT, "dup@example.com")).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(UUID.randomUUID(), TENANT, "dup@example.com", "已有",
                        null, true, NOW, false)));
        BizException duplicate = assertThrows(BizException.class, () ->
                service.createServiceAccount(TENANT, ACTOR, "dup@example.com", "新账号"));
        assertEquals(ErrorCode.CONFLICT, duplicate.errorCode());
        verify(accounts, never()).insert(any(), any());

        when(accounts.findByEmail(TENANT, "race@example.com")).thenReturn(Optional.empty());
        when(accounts.insert(any(), isNull())).thenReturn(false);
        BizException race = assertThrows(BizException.class, () ->
                service.createServiceAccount(TENANT, ACTOR, "race@example.com", "并发"));
        assertEquals(ErrorCode.CONFLICT, race.errorCode());
    }

    @Test
    void resendOnlyTouchesAccountsInCallerTenant() {
        UUID userId = UUID.randomUUID();
        when(accounts.findById(userId, TENANT)).thenReturn(Optional.empty());
        BizException otherTenant = assertThrows(BizException.class, () ->
                service.resendAccountActivation(TENANT, ACTOR, userId));
        assertEquals(ErrorCode.NOT_FOUND, otherTenant.errorCode());
        verify(activations, never()).issueAndSend(any(), any(), any(), any(), any());
    }

    @Test
    void resendActivatedOrPlatformAccountIsRejected() {
        UUID activatedId = UUID.randomUUID();
        when(accounts.findById(activatedId, TENANT)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(activatedId, TENANT, "a@example.com", "已激活",
                        null, true, NOW, false)));
        BizException activated = assertThrows(BizException.class, () ->
                service.resendAccountActivation(TENANT, ACTOR, activatedId));
        assertEquals(ErrorCode.CONFLICT, activated.errorCode());

        UUID platformId = UUID.randomUUID();
        when(accounts.findById(platformId, TENANT)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(platformId, TENANT, "p@example.com", "平台",
                        AdminLevel.PLATFORM_ADMIN, false, NOW, false)));
        BizException platform = assertThrows(BizException.class, () ->
                service.resendAccountActivation(TENANT, ACTOR, platformId));
        assertEquals(ErrorCode.NOT_FOUND, platform.errorCode());
    }

    @Test
    void resendIssuesNewLinkAndAudits() {
        UUID userId = UUID.randomUUID();
        when(accounts.findById(userId, TENANT)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(userId, TENANT, "e@example.com", "工程师",
                        null, false, NOW, false)));
        when(activations.issueAndSend(TENANT, userId, "e@example.com", "工程师", ACTOR))
                .thenReturn(new AccountActivationService.Delivery("https://console/invitations/new", true));

        AccountActivationService.Delivery delivery = service.resendAccountActivation(TENANT, ACTOR, userId);

        assertEquals("https://console/invitations/new", delivery.activationUrl());
        verify(audit).record(eq(TENANT), eq(ACTOR), isNull(), eq(AuditActions.ACTIVATION_RESEND),
                eq(userId.toString()), any());
    }

    @Test
    void listAccountsDelegatesWithTenant() {
        when(accounts.listByTenant(TENANT)).thenReturn(List.of());
        assertEquals(0, service.listAccounts(TENANT).size());
        verify(accounts).listByTenant(TENANT);
    }
}
