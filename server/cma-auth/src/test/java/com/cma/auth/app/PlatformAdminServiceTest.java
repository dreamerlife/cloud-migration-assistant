package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.auth.domain.Tenant;
import com.cma.auth.domain.TenantRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 平台管理员：创建租户与首个租户管理员、重发激活、权限与校验边界 */
@ExtendWith(MockitoExtension.class)
class PlatformAdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final UUID PLATFORM_TENANT = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();

    @Mock
    private TenantRepository tenants;
    @Mock
    private AdminAccountRepository accounts;
    @Mock
    private AccountActivationService activations;
    @Mock
    private AuditService audit;

    private PlatformAdminService service;

    @BeforeEach
    void setUp() {
        service = new PlatformAdminService(tenants, accounts, activations, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createTenantPersistsTenantAdminActivationAndAudits() {
        when(tenants.insert(any())).thenReturn(true);
        when(accounts.insert(any(), isNull())).thenReturn(true);
        when(activations.issueAndSend(any(), any(), eq("admin@example.com"), eq("租户管理员"), eq(ACTOR)))
                .thenReturn(new AccountActivationService.Delivery("https://console/invitations/t", true));

        PlatformAdminService.CreatedTenant created = service.createTenant(PLATFORM_TENANT, ACTOR, "客户A",
                " Admin@Example.com ", "租户管理员");

        assertEquals("客户A", created.tenant().name());
        assertEquals(Tenant.KIND_CUSTOMER, created.tenant().kind());
        assertEquals(AdminLevel.TENANT_ADMIN, created.admin().adminLevel());
        assertFalse(created.admin().activated());
        assertEquals("https://console/invitations/t", created.activationUrl());
        assertTrue(created.mailSent());

        ArgumentCaptor<Tenant> tenant = ArgumentCaptor.forClass(Tenant.class);
        verify(tenants).insert(tenant.capture());
        assertEquals(Tenant.KIND_CUSTOMER, tenant.getValue().kind());
        verify(audit).record(eq(PLATFORM_TENANT), eq(ACTOR), isNull(), eq(AuditActions.TENANT_CREATE),
                eq(tenant.getValue().id().toString()), any());
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(PLATFORM_TENANT), eq(ACTOR), isNull(), eq(AuditActions.ACCOUNT_CREATE),
                eq(created.admin().id().toString()), detail.capture());
        assertEquals("admin@example.com", detail.getValue().get("email"));
        assertEquals("TENANT_ADMIN", detail.getValue().get("adminLevel"));
    }

    @Test
    void createTenantRejectsInvalidInputAndDuplicateInsert() {
        assertThrows(BizException.class, () -> service.createTenant(PLATFORM_TENANT, ACTOR, " ", "a@b.com", "名"));
        BizException badEmail = assertThrows(BizException.class, () ->
                service.createTenant(PLATFORM_TENANT, ACTOR, "客户", "bad", "名"));
        assertEquals(ErrorCode.BAD_REQUEST, badEmail.errorCode());
        verify(tenants, never()).insert(any());

        when(tenants.insert(any())).thenReturn(true);
        when(accounts.insert(any(), isNull())).thenReturn(false);
        BizException duplicate = assertThrows(BizException.class, () ->
                service.createTenant(PLATFORM_TENANT, ACTOR, "客户", "a@b.com", "名"));
        assertEquals(ErrorCode.CONFLICT, duplicate.errorCode());
        verify(activations, never()).issueAndSend(any(), any(), anyString(), anyString(), any());
    }

    @Test
    void resendRevokesViaActivationServiceAndAudits() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(tenants.findById(tenantId)).thenReturn(Optional.of(
                new Tenant(tenantId, "客户", Tenant.KIND_CUSTOMER, NOW)));
        when(accounts.findById(userId, tenantId)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(userId, tenantId, "admin@example.com", "管理员",
                        AdminLevel.TENANT_ADMIN, false, NOW, false)));
        when(activations.issueAndSend(tenantId, userId, "admin@example.com", "管理员", ACTOR))
                .thenReturn(new AccountActivationService.Delivery("https://console/invitations/new", false));

        AccountActivationService.Delivery delivery =
                service.resendTenantAdminActivation(PLATFORM_TENANT, ACTOR, tenantId, userId);

        assertEquals("https://console/invitations/new", delivery.activationUrl());
        assertFalse(delivery.mailSent());
        verify(audit).record(eq(PLATFORM_TENANT), eq(ACTOR), isNull(), eq(AuditActions.ACTIVATION_RESEND),
                eq(userId.toString()), any());
    }

    @Test
    void resendRejectsActivatedOrPlatformOrMissingAccounts() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(tenants.findById(tenantId)).thenReturn(Optional.of(
                new Tenant(tenantId, "客户", Tenant.KIND_CUSTOMER, NOW)));
        when(accounts.findById(userId, tenantId)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(userId, tenantId, "admin@example.com", "管理员",
                        AdminLevel.TENANT_ADMIN, true, NOW, false)));
        BizException activated = assertThrows(BizException.class, () ->
                service.resendTenantAdminActivation(PLATFORM_TENANT, ACTOR, tenantId, userId));
        assertEquals(ErrorCode.CONFLICT, activated.errorCode());

        UUID platformTenant = UUID.randomUUID();
        when(tenants.findById(platformTenant)).thenReturn(Optional.of(
                new Tenant(platformTenant, "平台管理", Tenant.KIND_PLATFORM, NOW)));
        BizException platform = assertThrows(BizException.class, () ->
                service.resendTenantAdminActivation(PLATFORM_TENANT, ACTOR, platformTenant, userId));
        assertEquals(ErrorCode.NOT_FOUND, platform.errorCode());

        UUID otherUser = UUID.randomUUID();
        when(accounts.findById(otherUser, tenantId)).thenReturn(Optional.of(
                new AdminAccountRepository.AdminAccount(otherUser, tenantId, "e@example.com", "工程师",
                        null, false, NOW, false)));
        BizException nonAdmin = assertThrows(BizException.class, () ->
                service.resendTenantAdminActivation(PLATFORM_TENANT, ACTOR, tenantId, otherUser));
        assertEquals(ErrorCode.NOT_FOUND, nonAdmin.errorCode());
    }

    @Test
    void listTenantsDelegates() {
        when(tenants.listCustomerTenants()).thenReturn(List.of());
        assertEquals(0, service.listTenants().size());
    }
}
