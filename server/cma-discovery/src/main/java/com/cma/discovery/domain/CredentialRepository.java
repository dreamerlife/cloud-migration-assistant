package com.cma.discovery.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 凭据元数据仓储端口（T2-01）；credential 表启用并强制行级安全，查询与写入显式带租户条件。 */
public interface CredentialRepository {

    List<CredentialMetadata> findByProject(UUID tenantId, UUID projectId);

    Optional<CredentialMetadata> find(UUID tenantId, UUID projectId, String alias);

    /** 新增或更新（按项目 + 别名） */
    void upsert(CredentialMetadata metadata);

    /** 必须在事务内获取。即使元数据尚不存在，也要串行化同一别名的录入与使用。 */
    void lockAlias(UUID tenantId, UUID projectId, String alias);

    boolean inUse(UUID tenantId, UUID projectId, String alias);

    void beginDelete(CredentialMetadata credential);

    boolean delete(CredentialMetadata credential);

    void failDelete(CredentialMetadata credential);
}
