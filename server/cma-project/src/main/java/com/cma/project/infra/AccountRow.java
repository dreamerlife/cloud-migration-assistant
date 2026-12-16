package com.cma.project.infra;

import java.util.UUID;

/** app_user 查询的行投影 */
public class AccountRow {

    private UUID id;
    private String email;
    private String name;
    private String passwordHash;

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public String getEmail() { return email; }

    public void setEmail(String email) { this.email = email; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public String getPasswordHash() { return passwordHash; }

    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
}
