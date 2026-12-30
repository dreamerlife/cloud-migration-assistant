package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.Tenant;
import com.cma.auth.domain.TenantRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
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
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 平台管理员 bootstrap：幂等、配置不完整告警、弱密码启动失败 */
@ExtendWith(MockitoExtension.class)
class PlatformBootstrapServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");

    @Mock
    private TenantRepository tenants;
    @Mock
    private AdminAccountRepository accounts;
    @Mock
    private PasswordVerifier passwordVerifier;
    @Mock
    private AuditService audit;

    private PlatformBootstrapService service;

    @BeforeEach
    void setUp() {
        service = new PlatformBootstrapService(tenants, accounts, passwordVerifier, audit,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AdminAccountRepository.AdminAccount platformAdmin() {
        return new AdminAccountRepository.AdminAccount(UUID.randomUUID(), UUID.randomUUID(),
                "platform@example.com", "平台管理员", AdminLevel.PLATFORM_ADMIN, true, NOW, false);
    }

    @Test
    void rejectsMalformedAddressEvenWithAtSign() {
        assertThrows(BizException.class, () -> service.ensurePlatformAdmin("wrong@@example.com", "long-enough", ""));
    }

    @Test
    void skipsWhenPlatformAdminAlreadyExists() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.of(platformAdmin()));

        assertEquals(PlatformBootstrapService.Outcome.EXISTS,
                service.ensurePlatformAdmin("platform@example.com", "correct-horse", "管理员"));

        verify(tenants, never()).findPlatformTenant();
        verify(accounts, never()).insert(any(), anyString());
    }

    @Test
    void reportsNotConfiguredWhenBothMissing() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty());
        assertEquals(PlatformBootstrapService.Outcome.NOT_CONFIGURED,
                service.ensurePlatformAdmin("", "", ""));
        verify(accounts, never()).insert(any(), any());
    }

    @Test
    void reportsIncompleteWhenOnlyOneConfigPresent() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty());
        assertEquals(PlatformBootstrapService.Outcome.INCOMPLETE,
                service.ensurePlatformAdmin("platform@example.com", "", ""));
        assertEquals(PlatformBootstrapService.Outcome.INCOMPLETE,
                service.ensurePlatformAdmin("", "correct-horse", ""));
        verify(accounts, never()).insert(any(), any());
    }

    @Test
    void createsPlatformTenantAndAdminWithHashedPasswordAndAudit() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty());
        when(tenants.findPlatformTenant()).thenReturn(Optional.empty());
        when(tenants.insert(any())).thenReturn(true);
        when(passwordVerifier.encode("correct-horse")).thenReturn("$2a$10$hash");
        when(accounts.insert(any(), eq("$2a$10$hash"))).thenReturn(true);

        PlatformBootstrapService.Outcome outcome =
                service.ensurePlatformAdmin("Platform@Example.com", "correct-horse", "管理员");

        assertEquals(PlatformBootstrapService.Outcome.CREATED, outcome);
        ArgumentCaptor<Tenant> tenant = ArgumentCaptor.forClass(Tenant.class);
        verify(tenants).insert(tenant.capture());
        assertEquals(Tenant.KIND_PLATFORM, tenant.getValue().kind());
        ArgumentCaptor<AdminAccountRepository.AdminAccount> admin =
                ArgumentCaptor.forClass(AdminAccountRepository.AdminAccount.class);
        verify(accounts).insert(admin.capture(), eq("$2a$10$hash"));
        assertEquals(AdminLevel.PLATFORM_ADMIN, admin.getValue().adminLevel());
        assertEquals("platform@example.com", admin.getValue().email());
        assertEquals(tenant.getValue().id(), admin.getValue().tenantId());
        verify(audit).record(eq(tenant.getValue().id()), eq(admin.getValue().id()), isNull(),
                eq(AuditActions.PLATFORM_ADMIN_BOOTSTRAP), eq("platform@example.com"), any());
    }

    @Test
    void reusesExistingPlatformTenant() {
        Tenant platform = new Tenant(UUID.randomUUID(), "平台管理", Tenant.KIND_PLATFORM, NOW);
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty());
        when(tenants.findPlatformTenant()).thenReturn(Optional.of(platform));
        when(passwordVerifier.encode("correct-horse")).thenReturn("$2a$10$hash");
        when(accounts.insert(any(), eq("$2a$10$hash"))).thenReturn(true);

        service.ensurePlatformAdmin("platform@example.com", "correct-horse", null);

        verify(tenants, never()).insert(any());
        ArgumentCaptor<AdminAccountRepository.AdminAccount> admin =
                ArgumentCaptor.forClass(AdminAccountRepository.AdminAccount.class);
        verify(accounts).insert(admin.capture(), eq("$2a$10$hash"));
        assertEquals(platform.id(), admin.getValue().tenantId());
        assertEquals("平台管理员", admin.getValue().name());
    }

    @Test
    void weakPasswordOrInvalidEmailFailsFast() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty());
        assertThrows(IllegalStateException.class,
                () -> service.ensurePlatformAdmin("platform@example.com", "short", "管理员"));
        assertThrows(RuntimeException.class,
                () -> service.ensurePlatformAdmin("bad-email", "correct-horse", "管理员"));
        verify(tenants, never()).insert(any());
    }

    @Test
    void concurrentBootstrapConflictResolvesToExistingAdmin() {
        when(accounts.findPlatformAdmin()).thenReturn(Optional.empty(), Optional.of(platformAdmin()));
        when(tenants.findPlatformTenant()).thenReturn(Optional.of(
                new Tenant(UUID.randomUUID(), "平台管理", Tenant.KIND_PLATFORM, NOW)));
        when(passwordVerifier.encode("correct-horse")).thenReturn("$2a$10$hash");
        when(accounts.insert(any(), eq("$2a$10$hash"))).thenReturn(false);

        assertEquals(PlatformBootstrapService.Outcome.EXISTS,
                service.ensurePlatformAdmin("platform@example.com", "correct-horse", "管理员"));
    }
}
