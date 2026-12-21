package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.InventoryImportService;
import com.cma.discovery.domain.InventoryImportModels.ApplyDecision;
import com.cma.discovery.domain.InventoryTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * 资产清单导入与模板下载接口（T3-09，D-09 / D-02）。
 */
@RestController
@RequestMapping("/api/v1")
public class InventoryImportController {

    public record ApplyRequest(List<ApplyDecision> decisions) {}

    private final InventoryImportService service;

    public InventoryImportController(InventoryImportService service) {
        this.service = service;
    }

    @GetMapping(value = "/templates/inventory", produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    public ResponseEntity<byte[]> downloadTemplate() {
        byte[] bytes = service.buildTemplate();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + "\"" + InventoryTemplateBuilder.FILENAME + "\"")
                .body(bytes);
    }

    @PostMapping(value = "/projects/{projectId}/inventory-imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequirePerm(Permission.TASK)
    public ApiResponse<InventoryImportService.SummaryResult> upload(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_INVENTORY, "上传文件为空");
        }
        try {
            return ApiResponse.ok(service.uploadAndDiff(
                    principal.tenantId(), projectId, principal.userId(),
                    file.getOriginalFilename(), file.getBytes()));
        } catch (IOException e) {
            throw new BizException(ErrorCode.INVALID_INVENTORY, "读取上传文件失败");
        }
    }

    @PostMapping("/projects/{projectId}/inventory-imports/{importId}/apply")
    @RequirePerm(Permission.TASK)
    public ApiResponse<InventoryImportService.ApplyResult> apply(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @PathVariable UUID importId,
            @RequestBody(required = false) ApplyRequest req) {
        List<ApplyDecision> decisions = req == null ? List.of() : req.decisions();
        return ApiResponse.ok(service.apply(principal.tenantId(), projectId, principal.userId(), importId, decisions));
    }
}
