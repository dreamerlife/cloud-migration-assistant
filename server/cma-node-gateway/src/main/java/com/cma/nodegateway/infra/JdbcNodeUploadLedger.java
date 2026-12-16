package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeUploadLedger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 上报序号账本（T1-08，架构 9 断连续传）：{@code (node_id, seq)} 主键保证同一序号只入账一次。
 * 表启用行级安全但应用账号即属主，写入显式带租户。
 */
@Repository
public class JdbcNodeUploadLedger implements NodeUploadLedger {

    private static final String INSERT = """
            insert into node_upload (node_id, tenant_id, seq, kind) values (?, ?, ?, ?)
            on conflict (node_id, seq) do nothing returning seq
            """;

    private final JdbcTemplate jdbc;

    public JdbcNodeUploadLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean record(UUID nodeId, UUID tenantId, long seq, String kind) {
        List<Long> inserted = jdbc.query(INSERT, (rs, rowNum) -> rs.getLong(1), nodeId, tenantId, seq, kind);
        return !inserted.isEmpty();
    }

    @Override
    public int purgeOlderThan(Instant threshold) {
        return jdbc.update("delete from node_upload where received_at < ?", Timestamp.from(threshold));
    }
}
