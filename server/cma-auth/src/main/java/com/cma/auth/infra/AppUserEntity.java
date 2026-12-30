package com.cma.auth.infra;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import java.util.UUID;

/** app_user 表映射；登录前无租户上下文，租户条件由仓储显式追加 */
@TableName("app_user")
public class AppUserEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private UUID tenantId;
    private String email;
    private String name;
    private String passwordHash;
    private int failedAttempts;
    private Instant lockedUntil;
    private boolean customerAccount;
    private String adminLevel;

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

    public String getPasswordHash() { return passwordHash; }

    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public int getFailedAttempts() { return failedAttempts; }

    public void setFailedAttempts(int failedAttempts) { this.failedAttempts = failedAttempts; }

    public Instant getLockedUntil() { return lockedUntil; }

    public void setLockedUntil(Instant lockedUntil) { this.lockedUntil = lockedUntil; }

    public String getAdminLevel() { return adminLevel; }

    public void setAdminLevel(String adminLevel) { this.adminLevel = adminLevel; }
}
