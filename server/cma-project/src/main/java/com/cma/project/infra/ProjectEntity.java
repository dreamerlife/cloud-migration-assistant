package com.cma.project.infra;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cma.platform.persistence.StringArrayTypeHandler;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** project 表映射；clouds 为 PostgreSQL 数组列，需显式指定数组类型处理器 */
@TableName(value = "project", autoResultMap = true)
public class ProjectEntity {

    @TableId(type = IdType.INPUT)
    private UUID id;
    private UUID tenantId;
    private String name;
    private String customer;
    @TableField(typeHandler = StringArrayTypeHandler.class)
    private String[] clouds;
    private LocalDate startDate;
    private LocalDate endDate;
    private String status;
    private int retentionDays;
    /** 取消归档时需要写回 null，不能按"非空才更新"处理 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Instant archivedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public UUID getId() { return id; }

    public void setId(UUID id) { this.id = id; }

    public UUID getTenantId() { return tenantId; }

    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public String getCustomer() { return customer; }

    public void setCustomer(String customer) { this.customer = customer; }

    public String[] getClouds() { return clouds; }

    public void setClouds(String[] clouds) { this.clouds = clouds; }

    public LocalDate getStartDate() { return startDate; }

    public void setStartDate(LocalDate startDate) { this.startDate = startDate; }

    public LocalDate getEndDate() { return endDate; }

    public void setEndDate(LocalDate endDate) { this.endDate = endDate; }

    public String getStatus() { return status; }

    public void setStatus(String status) { this.status = status; }

    public int getRetentionDays() { return retentionDays; }

    public void setRetentionDays(int retentionDays) { this.retentionDays = retentionDays; }

    public Instant getArchivedAt() { return archivedAt; }

    public void setArchivedAt(Instant archivedAt) { this.archivedAt = archivedAt; }

    public Instant getCreatedAt() { return createdAt; }

    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }

    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
