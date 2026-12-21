package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class InventoryImportModels {

    public static final String FLAG_UNCOLLECTED = "未采集";
    public static final String FLAG_EXTRA = "清单外";

    public static final String CAT_MATCHED = "matched";
    public static final String CAT_UNCOLLECTED = "uncollected";
    public static final String CAT_EXTRA = "extra";
    public static final String CAT_CONFLICT = "conflict";

    public record InventoryRow(int rowNumber, String ip, String hostname, String appName, String owner, String env, String remark) {}
    public record BucketImportRow(int rowNumber, String provider, String region, String bucketName, Long objectCount, Long sizeBytes, String storageClass) {}
    public record ParsedInventory(List<InventoryRow> hostRows, List<BucketImportRow> bucketRows) {}
    public record FieldConflict(String field, String collectedValue, String importValue) {}
    public record DiffItem(String key, String category, UUID hostId, String ip, String hostname, InventoryRow row, List<FieldConflict> conflicts) {}
    public record DiffPayload(List<DiffItem> matched, List<DiffItem> uncollected, List<DiffItem> extra, List<DiffItem> conflicts, List<BucketImportRow> bucketRows) {}
    public record ImportRecord(UUID id, UUID tenantId, UUID projectId, String filename, String status, int totalRows, int matchedCount, int uncollectedCount, int extraCount, int conflictCount, String diffJson, UUID createdBy, Instant createdAt, Instant appliedAt, UUID appliedBy) {}
    public record ApplyDecision(String key, String field, String choice) {}
    public record ExistingHost(UUID id, String ip, String hostname, String appName, List<String> sources, List<String> flags, String fieldSourcesJson) {}

    private InventoryImportModels() {}
}
