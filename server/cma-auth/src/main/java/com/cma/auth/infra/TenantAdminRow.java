package com.cma.auth.infra;

import java.time.Instant;
import java.util.UUID;

/** 客户租户与首个租户管理员列表的行投影 */
public class TenantAdminRow {

    private UUID tenantId;
    private String tenantName;
    private Instant tenantCreatedAt;
    private UUID adminUserId;
    private String adminName;
    private String adminEmail;
    private Boolean adminActivated;

    public UUID getTenantId() { return tenantId; }

    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }

    public String getTenantName() { return tenantName; }

    public void setTenantName(String tenantName) { this.tenantName = tenantName; }

    public Instant getTenantCreatedAt() { return tenantCreatedAt; }

    public void setTenantCreatedAt(Instant tenantCreatedAt) { this.tenantCreatedAt = tenantCreatedAt; }

    public UUID getAdminUserId() { return adminUserId; }

    public void setAdminUserId(UUID adminUserId) { this.adminUserId = adminUserId; }

    public String getAdminName() { return adminName; }

    public void setAdminName(String adminName) { this.adminName = adminName; }

    public String getAdminEmail() { return adminEmail; }

    public void setAdminEmail(String adminEmail) { this.adminEmail = adminEmail; }

    public Boolean getAdminActivated() { return adminActivated; }

    public void setAdminActivated(Boolean adminActivated) { this.adminActivated = adminActivated; }
}
