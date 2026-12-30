package com.cma.auth.api;

import com.cma.auth.app.PlatformAdminService;
import com.cma.auth.app.TenantAdminService;
import com.cma.auth.domain.AdminAccountRepository;
import com.cma.auth.domain.TenantRepository;
import com.cma.common.AdminLevel;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/** 平台管理员与租户管理员接口的请求与响应 DTO（只做协议映射） */
public final class AdminDtos {

    private AdminDtos() {}

    public record CreateTenantRequest(
            @NotBlank(message = "不能为空") @Size(max = 128, message = "长度不能超过 128 位") String name,
            @NotBlank(message = "不能为空") @Email(message = "格式不正确")
            @Size(max = 255, message = "长度不能超过 255 位") String adminEmail,
            @NotBlank(message = "不能为空") @Size(max = 64, message = "长度不能超过 64 位") String adminName) {}

    public record AssignAdminRequest(
            @NotBlank(message = "不能为空") @Email(message = "格式不正确")
            @Size(max = 255, message = "长度不能超过 255 位") String email,
            @Size(max = 64, message = "长度不能超过 64 位") String name,
            @NotNull(message = "请选择账号来源") Boolean existing) {}

    public record CreateAccountRequest(
            @NotBlank(message = "不能为空") @Email(message = "格式不正确")
            @Size(max = 255, message = "长度不能超过 255 位") String email,
            @NotBlank(message = "不能为空") @Size(max = 64, message = "长度不能超过 64 位") String name) {}

    public record AccountView(UUID id, UUID tenantId, String email, String name, AdminLevel adminLevel,
                              boolean activated, Instant createdAt, boolean customerAccount) {
        static AccountView from(AdminAccountRepository.AdminAccount account) {
            return new AccountView(account.id(), account.tenantId(), account.email(), account.name(),
                    account.adminLevel(), account.activated(), account.createdAt(), account.customerAccount());
        }
    }

    public record TenantView(UUID id, String name, Instant createdAt, UUID adminUserId, String adminName,
                             String adminEmail, boolean adminActivated) {
        static TenantView from(TenantRepository.TenantAdminView view) {
            return new TenantView(view.tenantId(), view.tenantName(), view.tenantCreatedAt(),
                    view.adminUserId(), view.adminName(), view.adminEmail(), view.adminActivated());
        }
    }

    public record TenantCreatedResponse(UUID tenantId, String tenantName, Instant createdAt, AccountView admin,
                                        String activationUrl, boolean mailSent) {
        static TenantCreatedResponse from(PlatformAdminService.CreatedTenant created) {
            return new TenantCreatedResponse(created.tenant().id(), created.tenant().name(),
                    created.tenant().createdAt(), AccountView.from(created.admin()), created.activationUrl(),
                    created.mailSent());
        }
    }

    public record AccountCreatedResponse(AccountView account, String activationUrl, boolean mailSent) {
        static AccountCreatedResponse from(TenantAdminService.CreatedAccount created) {
            return new AccountCreatedResponse(AccountView.from(created.account()), created.activationUrl(),
                    created.mailSent());
        }
    }

    public record ActivationResponse(String activationUrl, boolean mailSent) {
        static ActivationResponse from(com.cma.auth.app.AccountActivationService.Delivery delivery) {
            return new ActivationResponse(delivery.activationUrl(), delivery.mailSent());
        }
    }
}
