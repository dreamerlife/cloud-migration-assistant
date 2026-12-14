package com.cma.platform.audit;

/** 审计日志只追加，保留 ≥ 180 天（PRD 第 4 章） */
public interface AuditService {

    void record(String action, String target, String detail);
}
