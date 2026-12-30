package com.cma.platform.audit;

import com.cma.common.ApiResponse;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 审计日志接口（T1-06，需求 D-11）：按项目查询与导出 CSV，权限码 WORKBENCH。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/audit-logs")
@RequirePerm(Permission.WORKBENCH)
public class AuditController {

    private final AuditQueryService auditQueryService;
    private final AuditService auditService;

    public AuditController(AuditQueryService auditQueryService, AuditService auditService) {
        this.auditQueryService = auditQueryService;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResponse<PageResult<AuditLogRecord>> query(@PathVariable UUID projectId,
                                                        @RequestParam(required = false) String action,
                                                        @RequestParam(required = false) Instant from,
                                                        @RequestParam(required = false) Instant to,
                                                        @Valid PageQuery page) {
        return ApiResponse.ok(auditQueryService.query(projectId, action, from, to, page));
    }

    @GetMapping("/export")
    public ResponseEntity<String> export(@PathVariable UUID projectId,
                                         @RequestParam(required = false) String action,
                                         @RequestParam(required = false) Instant from,
                                         @RequestParam(required = false) Instant to) {
        String csv = auditQueryService.exportCsv(projectId, action, from, to);
        auditService.record(projectId, AuditActions.EXPORT, "audit-logs", Map.of("action", action == null ? "" : action));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-logs.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}
