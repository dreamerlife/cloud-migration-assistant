package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Ids;
import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.InventoryFileParser;
import com.cma.discovery.domain.InventoryImportModels.ApplyDecision;
import com.cma.discovery.domain.InventoryImportModels.BucketImportRow;
import com.cma.discovery.domain.InventoryImportModels.DiffItem;
import com.cma.discovery.domain.InventoryImportModels.DiffPayload;
import com.cma.discovery.domain.InventoryImportModels.ExistingHost;
import com.cma.discovery.domain.InventoryImportModels.FieldConflict;
import com.cma.discovery.domain.InventoryImportModels.ImportRecord;
import com.cma.discovery.domain.InventoryImportModels.InventoryRow;
import com.cma.discovery.domain.InventoryImportModels.ParsedInventory;
import com.cma.discovery.domain.InventoryImportRepository;
import com.cma.discovery.domain.InventoryTemplateBuilder;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.cma.discovery.domain.InventoryImportModels.CAT_CONFLICT;
import static com.cma.discovery.domain.InventoryImportModels.CAT_EXTRA;
import static com.cma.discovery.domain.InventoryImportModels.CAT_MATCHED;
import static com.cma.discovery.domain.InventoryImportModels.CAT_UNCOLLECTED;
import static com.cma.discovery.domain.InventoryImportModels.FLAG_EXTRA;
import static com.cma.discovery.domain.InventoryImportModels.FLAG_UNCOLLECTED;

/**
 * 资产清单导入与四类比对合并服务（T3-09，D-09 / D-02）。
 */
@Service
public class InventoryImportService {

    public record SummaryResult(
            UUID id,
            UUID projectId,
            String filename,
            String status,
            int totalRows,
            int matchedCount,
            int uncollectedCount,
            int extraCount,
            int conflictCount,
            int bucketRowCount,
            List<DiffItem> matched,
            List<DiffItem> uncollected,
            List<DiffItem> extra,
            List<DiffItem> conflicts,
            Instant createdAt
    ) {}

    public record ApplyResult(
            UUID id,
            String status,
            int createdHosts,
            int flaggedExtra,
            int resolvedConflicts,
            int importedBuckets
    ) {}

    private final InventoryImportRepository imports;
    private final HostReportRepository hosts;
    private final CloudResourceRepository cloudResources;
    private final ActiveProjectGuard projectGuard;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public InventoryImportService(InventoryImportRepository imports,
                                  HostReportRepository hosts,
                                  CloudResourceRepository cloudResources,
                                  ActiveProjectGuard projectGuard,
                                  AuditService audit,
                                  ObjectMapper mapper,
                                  Clock clock) {
        this.imports = imports;
        this.hosts = hosts;
        this.cloudResources = cloudResources;
        this.projectGuard = projectGuard;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    public byte[] buildTemplate() {
        return InventoryTemplateBuilder.build();
    }

    @Transactional
    public SummaryResult uploadAndDiff(UUID tenantId, UUID projectId, UUID userId, String filename, byte[] bytes) {
        projectGuard.requireWritable(projectId);
        ParsedInventory parsed = InventoryFileParser.parse(filename, bytes);
        List<ExistingHost> existing = imports.findProjectHosts(tenantId, projectId);
        DiffPayload diff = computeDiff(parsed.hostRows(), existing, parsed.bucketRows());

        UUID importId = Ids.uuidv7();
        Instant now = clock.instant();
        String safeName = (filename == null || filename.isBlank()) ? "inventory" : filename.trim();
        if (safeName.length() > 255) {
            safeName = safeName.substring(0, 255);
        }
        ImportRecord record = new ImportRecord(
                importId, tenantId, projectId, safeName, "pending",
                parsed.hostRows().size(),
                diff.matched().size(),
                diff.uncollected().size(),
                diff.extra().size(),
                diff.conflicts().size(),
                toJson(diff), userId, now, null, null
        );
        imports.insertImport(record);
        audit.record(tenantId, userId, projectId, AuditActions.INVENTORY_IMPORT, "inventory_import:" + importId,
                Map.of("filename", safeName, "rows", parsed.hostRows().size(),
                        "matched", diff.matched().size(), "uncollected", diff.uncollected().size(),
                        "extra", diff.extra().size(), "conflict", diff.conflicts().size(),
                        "buckets", parsed.bucketRows().size()));

        return new SummaryResult(
                importId, projectId, safeName, "pending",
                parsed.hostRows().size(),
                diff.matched().size(), diff.uncollected().size(), diff.extra().size(), diff.conflicts().size(),
                parsed.bucketRows().size(),
                diff.matched(), diff.uncollected(), diff.extra(), diff.conflicts(), now
        );
    }

    static DiffPayload computeDiff(List<InventoryRow> rows, List<ExistingHost> existing, List<BucketImportRow> bucketRows) {
        Map<String, ExistingHost> byIp = new HashMap<>();
        Map<String, ExistingHost> byHost = new HashMap<>();
        for (ExistingHost h : existing) {
            if (h.ip() != null && !h.ip().isBlank()) {
                byIp.put(h.ip().trim(), h);
            }
            if (h.hostname() != null && !h.hostname().isBlank()) {
                byHost.put(h.hostname().trim().toLowerCase(Locale.ROOT), h);
            }
        }

        Set<UUID> matchedHostIds = new HashSet<>();
        List<DiffItem> matched = new ArrayList<>();
        List<DiffItem> uncollected = new ArrayList<>();
        List<DiffItem> conflicts = new ArrayList<>();

        for (InventoryRow row : rows) {
            ExistingHost target = null;
            if (!row.ip().isEmpty()) {
                target = byIp.get(row.ip());
            } else if (!row.hostname().isEmpty()) {
                target = byHost.get(row.hostname().toLowerCase(Locale.ROOT));
            }
            String key = "row-" + row.rowNumber();
            if (target == null) {
                uncollected.add(new DiffItem(key, CAT_UNCOLLECTED, null, row.ip(), row.hostname(), row, List.of()));
                continue;
            }
            matchedHostIds.add(target.id());
            List<FieldConflict> fieldConflicts = new ArrayList<>();
            if (!row.hostname().isEmpty() && target.hostname() != null && !target.hostname().isBlank()
                    && !target.hostname().trim().equalsIgnoreCase(row.hostname())) {
                fieldConflicts.add(new FieldConflict("hostname", target.hostname().trim(), row.hostname()));
            }
            if (!row.appName().isEmpty() && target.appName() != null && !target.appName().isBlank()
                    && !target.appName().trim().equals(row.appName())) {
                fieldConflicts.add(new FieldConflict("app_name", target.appName().trim(), row.appName()));
            }
            if (!fieldConflicts.isEmpty()) {
                conflicts.add(new DiffItem(key, CAT_CONFLICT, target.id(), target.ip(), target.hostname(), row, fieldConflicts));
            } else {
                matched.add(new DiffItem(key, CAT_MATCHED, target.id(), target.ip(), target.hostname(), row, List.of()));
            }
        }

        List<DiffItem> extra = new ArrayList<>();
        for (ExistingHost h : existing) {
            if (!matchedHostIds.contains(h.id())) {
                extra.add(new DiffItem("host-" + h.id(), CAT_EXTRA, h.id(), h.ip(), h.hostname(), null, List.of()));
            }
        }
        return new DiffPayload(matched, uncollected, extra, conflicts, bucketRows);
    }

    @Transactional
    public ApplyResult apply(UUID tenantId, UUID projectId, UUID userId, UUID importId, List<ApplyDecision> decisions) {
        projectGuard.requireWritable(projectId);
        ImportRecord record = imports.findImport(tenantId, projectId, importId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "导入批次不存在"));
        if ("applied".equalsIgnoreCase(record.status())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该导入批次已确认合并");
        }
        DiffPayload diff = fromJson(record.diffJson(), DiffPayload.class);
        Instant now = clock.instant();

        Map<String, String> decisionMap = new HashMap<>();
        if (decisions != null) {
            for (ApplyDecision d : decisions) {
                if (d == null || d.key() == null || d.key().isBlank()
                        || d.field() == null || d.choice() == null) {
                    throw invalidDecision("冲突选择不能为空");
                }
                String field = d.field().trim().toLowerCase(Locale.ROOT);
                if (!"hostname".equals(field) && !"app_name".equals(field)) {
                    throw invalidDecision("冲突字段不合法: " + d.field());
                }
                String choice = d.choice().trim().toLowerCase(Locale.ROOT);
                if (!"collected".equals(choice) && !"import".equals(choice)) {
                    throw invalidDecision("冲突选择不合法: " + d.choice());
                }
                decisionMap.put(d.key().trim() + ":" + field, choice);
            }
        }

        int createdHosts = 0;
        for (DiffItem item : diff.uncollected()) {
            InventoryRow row = item.row();
            String payload = buildImportPayload(row);
            String ip = row.ip().isEmpty() ? null : row.ip();
            String hostname = row.hostname().isEmpty() ? null : row.hostname();
            UUID hostId = hosts.saveHost(tenantId, projectId, ip, hostname, HostSource.IMPORT, payload, now);
            if (hostId != null) {
                imports.addHostFlag(tenantId, projectId, hostId, FLAG_UNCOLLECTED);
                if (!row.appName().isEmpty()) {
                    UUID appId = imports.ensureApplication(tenantId, projectId, row.appName());
                    imports.updateHostApp(tenantId, projectId, hostId, appId, "import");
                }
                createdHosts++;
            }
        }

        int flaggedExtra = 0;
        for (DiffItem item : diff.extra()) {
            if (item.hostId() != null) {
                imports.addHostFlag(tenantId, projectId, item.hostId(), FLAG_EXTRA);
                flaggedExtra++;
            }
        }

        for (DiffItem item : diff.matched()) {
            if (item.hostId() != null && item.row() != null) {
                hosts.saveHost(tenantId, projectId, nullIfEmpty(item.ip()), nullIfEmpty(item.hostname()),
                        HostSource.IMPORT, buildImportPayload(item.row()), now);
            }
        }

        int resolvedConflicts = 0;
        for (DiffItem item : diff.conflicts()) {
            if (item.hostId() != null && item.row() != null) {
                hosts.saveHost(tenantId, projectId, nullIfEmpty(item.ip()), nullIfEmpty(item.hostname()),
                        HostSource.IMPORT, buildImportPayload(item.row()), now);
                for (FieldConflict c : item.conflicts()) {
                    String choice = decisionMap.getOrDefault(item.key() + ":" + c.field(), "collected");
                    boolean useImport = "import".equals(choice);
                    if (useImport) {
                        if ("hostname".equals(c.field())) {
                            imports.updateHostHostname(tenantId, projectId, item.hostId(), c.importValue(), "import");
                        } else if ("app_name".equals(c.field())) {
                            UUID appId = imports.ensureApplication(tenantId, projectId, c.importValue());
                            imports.updateHostApp(tenantId, projectId, item.hostId(), appId, "import");
                        }
                    }
                    imports.insertAdjustment(tenantId, projectId, importId, item.hostId(),
                            c.field(), c.collectedValue(), c.importValue(), useImport ? "import" : "collected", userId);
                    resolvedConflicts++;
                }
            }
        }

        int importedBuckets = 0;
        if (cloudResources != null && diff.bucketRows() != null) {
            for (BucketImportRow b : diff.bucketRows()) {
                String provider = b.provider().isEmpty() ? "unknown" : b.provider();
                String region = b.region().isEmpty() ? "default" : b.region();
                Map<String, Object> raw = new LinkedHashMap<>();
                raw.put("source", "customer_import");
                raw.put("name", b.bucketName());
                if (b.objectCount() != null) raw.put("object_count", b.objectCount());
                if (b.sizeBytes() != null) raw.put("size_bytes", b.sizeBytes());
                if (!b.storageClass().isEmpty()) raw.put("storage_class", b.storageClass());
                cloudResources.upsertResource(new CloudResource(
                        Ids.uuidv7(), tenantId, projectId, provider, region, "bucket",
                        b.bucketName(), b.bucketName(),
                        toJson(raw), now));
                importedBuckets++;
            }
        }

        imports.markApplied(tenantId, projectId, importId, userId);
        audit.record(tenantId, userId, projectId, AuditActions.INVENTORY_IMPORT_APPLY, "inventory_import:" + importId,
                Map.of("createdHosts", createdHosts, "flaggedExtra", flaggedExtra,
                        "resolvedConflicts", resolvedConflicts, "importedBuckets", importedBuckets));
        return new ApplyResult(importId, "applied", createdHosts, flaggedExtra, resolvedConflicts, importedBuckets);
    }

    private String buildImportPayload(InventoryRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("source", "import");
        if (!row.ip().isEmpty()) map.put("ip", row.ip());
        if (!row.hostname().isEmpty()) map.put("hostname", row.hostname());
        if (!row.appName().isEmpty()) map.put("app_name", row.appName());
        if (!row.owner().isEmpty()) map.put("owner", row.owner());
        if (!row.env().isEmpty()) map.put("env", row.env());
        if (!row.remark().isEmpty()) map.put("remark", row.remark());
        return toJson(map);
    }

    private String toJson(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 反序列化失败", e);
        }
    }

    private static String nullIfEmpty(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static BizException invalidDecision(String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation("decisions", message)));
    }
}
