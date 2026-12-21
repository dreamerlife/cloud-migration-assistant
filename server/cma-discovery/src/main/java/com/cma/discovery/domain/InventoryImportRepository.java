package com.cma.discovery.domain;

import com.cma.discovery.domain.InventoryImportModels.ExistingHost;
import com.cma.discovery.domain.InventoryImportModels.ImportRecord;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InventoryImportRepository {
    void insertImport(ImportRecord record);
    Optional<ImportRecord> findImport(UUID tenantId, UUID projectId, UUID importId);
    void markApplied(UUID tenantId, UUID projectId, UUID importId, UUID appliedBy);
    List<ExistingHost> findProjectHosts(UUID tenantId, UUID projectId);
    UUID ensureApplication(UUID tenantId, UUID projectId, String appName);
    void addHostFlag(UUID tenantId, UUID projectId, UUID hostId, String flag);
    void updateHostApp(UUID tenantId, UUID projectId, UUID hostId, UUID appId, String source);
    void updateHostHostname(UUID tenantId, UUID projectId, UUID hostId, String hostname, String source);
    void insertAdjustment(UUID tenantId, UUID projectId, UUID importId, UUID hostId, String fieldName, String collectedValue, String importValue, String chosenSource, UUID createdBy);
}
