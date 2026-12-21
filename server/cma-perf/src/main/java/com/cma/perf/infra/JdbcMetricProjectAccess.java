package com.cma.perf.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.perf.domain.MetricProjectAccess;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** 校验指标上报目标项目是否存在且未归档（归档返回 40302） */
@Repository
public class JdbcMetricProjectAccess implements MetricProjectAccess {

    private final JdbcTemplate jdbc;

    public JdbcMetricProjectAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void requireWritable(UUID tenantId, UUID projectId) {
        List<String> rows = jdbc.queryForList(
                "select status from project where tenant_id = ? and id = ?",
                String.class, tenantId, projectId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "项目不存在");
        }
        if ("archived".equalsIgnoreCase(rows.get(0))) {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED, "归档项目只读，拒绝上报指标");
        }
    }
}
