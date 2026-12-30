package com.cma.project.infra;

import java.util.UUID;

/** 成员列表查询的行投影 */
public class MemberRow {

    private UUID userId;
    private String[] roles;
    private String email;
    private String name;
    private String passwordHash;
    private boolean serviceEligible;

    public UUID getUserId() { return userId; }

    public void setUserId(UUID userId) { this.userId = userId; }

    public String[] getRoles() { return roles; }

    public void setRoles(String[] roles) { this.roles = roles; }

    public String getEmail() { return email; }

    public void setEmail(String email) { this.email = email; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public String getPasswordHash() { return passwordHash; }

    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public boolean isServiceEligible() { return serviceEligible; }

    public void setServiceEligible(boolean serviceEligible) { this.serviceEligible = serviceEligible; }
}
