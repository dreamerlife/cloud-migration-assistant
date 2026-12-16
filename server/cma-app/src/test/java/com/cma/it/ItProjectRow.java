package com.cma.it;

/** 测试专用：project 表的行投影，uuid 列按文本读取 */
public class ItProjectRow {

    private String id;
    private String tenantId;
    private String name;

    public String getId() { return id; }

    public void setId(String id) { this.id = id; }

    public String getTenantId() { return tenantId; }

    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }
}
