package com.cma.auth.infra;

import java.time.Instant;
import java.util.UUID;

/** account_activation 查询的行投影 */
public class AccountActivationRow {

    private UUID id;
    private UUID tenantId;
    private UUID userId;
    private String email;
    private Instant expiresAt;
    private Instant acceptedAt;
    private Instant revokedAt;

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public UUID getTenantId() { return tenantId; }

    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }

    public UUID getUserId() { return userId; }

    public void setUserId(UUID userId) { this.userId = userId; }

    public String getEmail() { return email; }

    public void setEmail(String email) { this.email = email; }

    public Instant getExpiresAt() { return expiresAt; }

    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public Instant getAcceptedAt() { return acceptedAt; }

    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }

    public Instant getRevokedAt() { return revokedAt; }

    public void setRevokedAt(Instant revokedAt) { this.revokedAt = revokedAt; }
}
