package com.cma.perf.domain;

import java.util.UUID;

/** 指标写入前的项目可写性校验（归档项目拒绝 40302） */
public interface MetricProjectAccess {

    void requireWritable(UUID tenantId, UUID projectId);
}
