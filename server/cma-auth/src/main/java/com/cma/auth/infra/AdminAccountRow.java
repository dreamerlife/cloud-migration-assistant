package com.cma.auth.infra;

import java.time.Instant;
import java.util.UUID;

/** app_user 管理员/账号管理查询的行投影 */
public class AdminAccountRow {

    private UUID id;
    private UUID tenantId;
    private String email;
    private String name;
    private boolean customerAccount;
    private String adminLevel;
    private String passwordHash;
    private Instant createdAt;

    public boolean isCustomerAccount() { return customerAccount; }

    public void setCustomerAccount(boolean customerAccount) { this.customerAccount = customerAccount; }

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public UUID getTenantId() { return tenantId; }

    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }

    public String getEmail() { return email; }

    public void setEmail(String email) { this.email = email; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public String getAdminLevel() { return adminLevel; }

    public void setAdminLevel(String adminLevel) { this.adminLevel = adminLevel; }

    public String getPasswordHash() { return passwordHash; }

    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public Instant getCreatedAt() { return createdAt; }

    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
