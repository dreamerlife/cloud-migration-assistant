package com.cma.auth.api;

import com.cma.auth.app.TenantAdminService;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.common.AdminLevel;
import com.cma.common.ApiResponse;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.RequireAdmin;
import com.cma.platform.audit.AuditLogRecord;
import com.cma.platform.audit.AuditQueryService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 租户管理员接口：查看本租户账号、开通服务方账号、重发未激活账号的激活链接。
 * 租户只取自登录主体，不接受请求参数指定 tenantId；不分配项目角色。
 */
@RestController
@RequestMapping("/api/v1/tenant")
@RequireAdmin(AdminLevel.TENANT_ADMIN)
public class TenantAdminController {

    private final TenantAdminService tenant;
    private final AuditQueryService audits;

    public TenantAdminController(AuditQueryService audits, TenantAdminService tenant) {
        this.audits = audits;
        this.tenant = tenant;
    }

    @GetMapping("/accounts")
    public ApiResponse<List<AdminDtos.AccountView>> listAccounts(
            @AuthenticationPrincipal CmaPrincipal principal) {
        return ApiResponse.ok(tenant.listAccounts(principal.tenantId()).stream()
                .map(AdminDtos.AccountView::from).toList());
    }

    @PostMapping("/accounts")
    public ApiResponse<AdminDtos.AccountCreatedResponse> createAccount(
            @AuthenticationPrincipal CmaPrincipal principal,
            @Valid @RequestBody AdminDtos.CreateAccountRequest request) {
        TenantAdminService.CreatedAccount created = tenant.createServiceAccount(principal.tenantId(),
                principal.userId(), request.email(), request.name());
        return ApiResponse.ok(AdminDtos.AccountCreatedResponse.from(created));
    }

    @PostMapping("/accounts/{userId}/resend-activation")
    public ApiResponse<AdminDtos.ActivationResponse> resendAccountActivation(
            @AuthenticationPrincipal CmaPrincipal principal, @PathVariable UUID userId) {
        return ApiResponse.ok(AdminDtos.ActivationResponse.from(tenant.resendAccountActivation(
                principal.tenantId(), principal.userId(), userId)));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<AuditLogRecord>> auditLogs(
            @RequestParam(required = false) String action, @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @Valid PageQuery page) {
        return ApiResponse.ok(audits.management(action, from, to, page));
    }
}
