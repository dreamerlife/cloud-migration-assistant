package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CredentialService;
import com.cma.discovery.domain.CredentialMetadata;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 凭据接口（T2-01）：控制台只保存别名与元数据，凭据明文经选中在线采集节点的 mTLS 流
 * 下发到节点 vault；列表权限 VIEW，录入与删除权限 TASK（仅交付工程师）。
 * 归档项目上的 POST / DELETE 由归档守卫统一返回 40302。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/credentials")
public class CredentialController {

    private final CredentialService credentials;

    public CredentialController(CredentialService credentials) {
        this.credentials = credentials;
    }

    @GetMapping
    @RequirePerm(Permission.VIEW)
    public ApiResponse<List<CredentialDtos.CredentialResponse>> list(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId) {
        return ApiResponse.ok(credentials.list(principal.tenantId(), projectId).stream()
                .map(metadata -> CredentialDtos.CredentialResponse.of(metadata,
                        credentials.inUse(principal.tenantId(), projectId, metadata.alias())))
                .toList());
    }

    @PostMapping
    @RequirePerm(Permission.TASK)
    public ApiResponse<CredentialDtos.CredentialResponse> save(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @Valid @RequestBody CredentialDtos.SaveRequest request) {
        CredentialMetadata saved = credentials.save(principal.tenantId(), projectId, principal.userId(),
                request.alias(), request.nodeId(), request.type(), request.username(), request.secret(),
                request.passphrase(), request.autoDelete());
        return ApiResponse.ok(CredentialDtos.CredentialResponse.of(saved));
    }

    @DeleteMapping("/{alias}")
    @RequirePerm(Permission.TASK)
    public ApiResponse<Void> delete(@AuthenticationPrincipal TenantAware principal,
                                    @PathVariable UUID projectId, @PathVariable String alias) {
        credentials.delete(principal.tenantId(), projectId, principal.userId(), alias);
        return ApiResponse.ok(null);
    }
}
