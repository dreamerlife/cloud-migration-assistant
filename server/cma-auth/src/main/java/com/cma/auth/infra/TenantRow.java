package com.cma.auth.infra;

import java.time.Instant;
import java.util.UUID;

/** tenant 查询的行投影 */
public class TenantRow {

    private UUID id;
    private String name;
    private String kind;
    private Instant createdAt;

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public String getKind() { return kind; }

    public void setKind(String kind) { this.kind = kind; }

    public Instant getCreatedAt() { return createdAt; }

    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
