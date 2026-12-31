package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.CustomerScope;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.HostQueryService;
import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostSummary;
import com.cma.discovery.domain.SudoersTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 资源清单接口（T2-11，D-04）：主机列表（筛选、分页）、主机详情与筛选项。
 * 查看权限 VIEW；客户角色仅可查看已定版结果（未定版 40303）；归档项目仍可只读查看。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/hosts")
public class HostController {

    private final HostQueryService hosts;

    public HostController(HostQueryService hosts) {
        this.hosts = hosts;
    }

    @GetMapping
    @RequirePerm(Permission.VIEW)
    public ApiResponse<PageResult<HostDtos.SummaryResponse>> list(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId, @Valid PageQuery page,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String source,
            @RequestParam(required = false) UUID appId, @RequestParam(required = false) String tag,
            @RequestParam(required = false) String powerStatus, @RequestParam(required = false) String agentStatus) {
        PageResult<HostSummary> result = hosts.list(principal.tenantId(), projectId, page, keyword, source, appId,
                tag, powerStatus, agentStatus);
        return ApiResponse.ok(new PageResult<>(result.items().stream()
                .map(HostDtos.SummaryResponse::of).toList(), result.total(), result.page(), result.size()));
    }

    @GetMapping("/filters")
    @RequirePerm(Permission.VIEW)
    public ApiResponse<HostDtos.FiltersResponse> filters(@AuthenticationPrincipal TenantAware principal,
                                                         @PathVariable UUID projectId) {
        return ApiResponse.ok(HostDtos.FiltersResponse.of(hosts.filters(principal.tenantId(), projectId)));
    }

    @GetMapping("/{hostId}")
    @RequirePerm(Permission.VIEW)
    public ApiResponse<HostDtos.DetailResponse> detail(@AuthenticationPrincipal TenantAware principal,
                                                       @PathVariable UUID projectId, @PathVariable UUID hostId) {
        HostDetail detail = hosts.detail(principal.tenantId(), projectId, hostId);
        return ApiResponse.ok(HostDtos.DetailResponse.of(detail));
    }

    /** 受权下载 PRD 3.2.3 只读 sudoers 配置片段（D-07，T3-08）。 */
    @GetMapping(value = "/sudoers", produces = MediaType.TEXT_PLAIN_VALUE)
    @RequirePerm(Permission.VIEW)
    public ResponseEntity<String> downloadSudoers(@AuthenticationPrincipal TenantAware principal,
                                                  @PathVariable UUID projectId) {
        CustomerScope.requireFrozen();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/plain; charset=utf-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=" + "\"" + SudoersTemplate.FILENAME + "\"")
                .body(SudoersTemplate.CONTENT);
    }
}
