package com.cma.auth.api;

import com.cma.auth.app.PlatformAdminService;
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
 * 平台管理员接口：创建客户租户及首个租户管理员、查看客户租户列表、重发未激活租户管理员的激活链接。
 * 仅平台管理员可调用；不访问任何租户项目业务数据。
 */
@RestController
@RequestMapping("/api/v1/platform")
@RequireAdmin(AdminLevel.PLATFORM_ADMIN)
public class PlatformAdminController {

    private final PlatformAdminService platform;
    private final AuditQueryService audits;

    public PlatformAdminController(AuditQueryService audits, PlatformAdminService platform) {
        this.audits = audits;
        this.platform = platform;
    }

    @GetMapping("/tenants")
    public ApiResponse<List<AdminDtos.TenantView>> listTenants() {
        return ApiResponse.ok(platform.listTenants().stream().map(AdminDtos.TenantView::from).toList());
    }

    @PostMapping("/tenants")
    public ApiResponse<AdminDtos.TenantCreatedResponse> createTenant(
            @AuthenticationPrincipal CmaPrincipal principal,
            @Valid @RequestBody AdminDtos.CreateTenantRequest request) {
        PlatformAdminService.CreatedTenant created = platform.createTenant(principal.tenantId(), principal.userId(),
                request.name(), request.adminEmail(), request.adminName());
        return ApiResponse.ok(AdminDtos.TenantCreatedResponse.from(created));
    }

    @PostMapping("/tenants/{tenantId}/admins")
    public ApiResponse<AdminDtos.ActivationResponse> assignAdmin(
            @AuthenticationPrincipal CmaPrincipal principal, @PathVariable UUID tenantId,
            @Valid @RequestBody AdminDtos.AssignAdminRequest request) {
        return ApiResponse.ok(AdminDtos.ActivationResponse.from(platform.assignAdmin(
                principal.tenantId(), principal.userId(), tenantId, request.email(), request.name(), request.existing())));
    }

    @PostMapping("/tenants/{tenantId}/admins/{userId}/resend-activation")
    public ApiResponse<AdminDtos.ActivationResponse> resendTenantAdminActivation(
            @AuthenticationPrincipal CmaPrincipal principal,
            @PathVariable UUID tenantId, @PathVariable UUID userId) {
        return ApiResponse.ok(AdminDtos.ActivationResponse.from(
                platform.resendTenantAdminActivation(principal.tenantId(), principal.userId(), tenantId, userId)));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<AuditLogRecord>> auditLogs(
            @RequestParam(required = false) String action, @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @Valid PageQuery page) {
        return ApiResponse.ok(audits.management(action, from, to, page));
    }
}
