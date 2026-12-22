package com.cma.perf.infra;

import com.cma.perf.domain.MetricRepository;
import com.cma.perf.domain.MetricRow;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 PostgreSQL CopyManager 的 metric_1m 高吞吐批量写入仓储（T3-12）。
 * 通过事务级临时表 + COPY FROM STDIN + ON CONFLICT DO UPDATE 实现幂等去重/补采回填；
 * 使用 DataSourceUtils.getConnection 参与 Spring 当前事务（归档/异常时可回滚）。
 */
@Repository
public class JdbcMetricRepository implements MetricRepository {

    private static final String CREATE_STAGE_SQL = """
            create temp table if not exists _metric_1m_stage (
                tenant_id uuid not null,
                host_id uuid not null,
                metric varchar(16) not null,
                ts timestamptz not null,
                avg double precision not null,
                max double precision not null,
                source varchar(16) not null
            ) on commit drop
            """;

    private static final String TRUNCATE_STAGE_SQL = "truncate table _metric_1m_stage";

    private static final String COPY_SQL =
            "copy _metric_1m_stage (tenant_id, host_id, metric, ts, avg, max, source) from stdin with (format csv)";

    private static final String MERGE_SQL = """
            insert into metric_1m (tenant_id, host_id, metric, ts, avg, max, source)
            select tenant_id, host_id, metric, ts, avg, max, source
            from _metric_1m_stage
            on conflict (tenant_id, host_id, metric, ts) do update set
                avg = excluded.avg,
                max = excluded.max,
                source = excluded.source
            where (
                case excluded.source
                    when 'agent' then 3
                    when 'ssh' then 2
                    when 'winrm' then 2
                    when 'cloud_api' then 1
                    else 0 end
                >
                case metric_1m.source
                    when 'agent' then 3
                    when 'ssh' then 2
                    when 'winrm' then 2
                    when 'cloud_api' then 1
                    else 0 end
            ) or metric_1m.source = excluded.source
            """;

    private final DataSource dataSource;

    public JdbcMetricRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public int copyUpsert(List<MetricRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        // 同批内去重：同一分钟冲突按来源优先级取优（agent > 无代理 > cloud_api > 未知），
        // 同优先级保留后到者，避免 ON CONFLICT DO UPDATE 报 "cannot affect row a second time"。
        Map<MetricKey, MetricRow> dedup = new LinkedHashMap<>(rows.size());
        for (MetricRow row : rows) {
            MetricKey key = new MetricKey(row.tenantId(), row.hostId(), row.metric(), row.ts());
            MetricRow existing = dedup.get(key);
            if (existing == null || priority(row.source()) >= priority(existing.source())) {
                dedup.put(key, row);
            }
        }

        StringBuilder csv = new StringBuilder(dedup.size() * 112);
        for (MetricRow row : dedup.values()) {
            csv.append(row.tenantId()).append(',')
                    .append(row.hostId()).append(',')
                    .append(row.metric()).append(',')
                    .append(row.ts()).append(',')
                    .append(row.avg()).append(',')
                    .append(row.max()).append(',')
                    .append('"').append(row.source().replace("\"", "\"\"")).append('"').append('\n');
        }

        Connection conn = DataSourceUtils.getConnection(dataSource);
        try {
            try (Statement st = conn.createStatement()) {
                st.execute(CREATE_STAGE_SQL);
                st.execute(TRUNCATE_STAGE_SQL);
            }
            PGConnection pgConn = conn.unwrap(PGConnection.class);
            CopyManager copyManager = pgConn.getCopyAPI();
            copyManager.copyIn(COPY_SQL, new StringReader(csv.toString()));
            try (Statement st = conn.createStatement()) {
                return st.executeUpdate(MERGE_SQL);
            }
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("metric_1m COPY batch insert failed", e);
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
    }

    private static int priority(String source) {
        if (source == null) {
            return 0;
        }
        return switch (source.toLowerCase(java.util.Locale.ROOT)) {
            case "agent" -> 3;
            case "ssh", "winrm" -> 2;
            case "cloud_api" -> 1;
            default -> 0;
        };
    }

    private record MetricKey(UUID tenantId, UUID hostId, String metric, java.time.Instant ts) {}
}
