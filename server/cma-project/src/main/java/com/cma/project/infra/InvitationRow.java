package com.cma.project.infra;

import java.time.Instant;
import java.util.UUID;

/** invitation 查询的行投影 */
public class InvitationRow {

    private UUID id;
    private UUID tenantId;
    private UUID projectId;
    private UUID userId;
    private String role;
    private Instant expiresAt;
    private Instant acceptedAt;
    private String email;

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public UUID getTenantId() { return tenantId; }

    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }

    public UUID getProjectId() { return projectId; }

    public void setProjectId(UUID projectId) { this.projectId = projectId; }

    public UUID getUserId() { return userId; }

    public void setUserId(UUID userId) { this.userId = userId; }

    public String getRole() { return role; }

    public void setRole(String role) { this.role = role; }

    public Instant getExpiresAt() { return expiresAt; }

    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public Instant getAcceptedAt() { return acceptedAt; }

    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }

    public String getEmail() { return email; }

    public void setEmail(String email) { this.email = email; }
}
