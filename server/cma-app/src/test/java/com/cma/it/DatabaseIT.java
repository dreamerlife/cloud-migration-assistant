package com.cma.it;

import com.cma.common.Ids;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Flyway 执行 V1；UUIDv7 在 PostgreSQL 中按生成顺序排序 */
class DatabaseIT extends IntegrationTestBase {

    private static final Set<String> V1_TABLES = Set.of("tenant", "app_user", "project", "member", "node", "application",
            "collect_task", "host", "host_snapshot", "metric_1m", "metric_stat", "connection", "assessment_auto",
            "assessment_override", "assessment_version", "risk", "survey_answer", "survey_link", "migration_task",
            "migration_diff", "ai_call_log", "audit_log");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void flywayAppliedV1() {
        Boolean success = jdbc.queryForObject(
                "select success from flyway_schema_history where version = '1'", Boolean.class);
        assertEquals(Boolean.TRUE, success);
        List<String> tables = jdbc.queryForList(
                "select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = 'public' and c.relkind in ('r', 'p') and c.relispartition = false",
                String.class);
        assertTrue(tables.containsAll(V1_TABLES), "missing tables: " + V1_TABLES.stream().filter(t -> !tables.contains(t)).toList());
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "select relrowsecurity from pg_class where relname = 'project'", Boolean.class));
    }

    @Test
    void forcesRowLevelSecurityOnMultiTenantTablesAndKeepsNodeDirectoryOpen() {
        Set<String> rlsTables = Set.of("project", "member", "node", "application", "collect_task", "host",
                "host_snapshot", "metric_stat", "connection", "assessment_auto", "assessment_override",
                "assessment_version", "risk", "survey_answer", "migration_task", "migration_diff", "ai_call_log",
                "node_upload", "credential", "host_middleware", "agent_install_token", "cloud_resource", "cloud_sync_supplement", "inventory_import", "inventory_adjustment", "metric_gap",
                "perf_sampling", "perf_sampling_binding", "host_deletion_tombstone");
        List<String> forced = jdbc.queryForList(
                "select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                        + "where n.nspname = 'public' and c.relforcerowsecurity",
                String.class);
        assertTrue(forced.containsAll(rlsTables), "未强制行级安全的表: "
                + rlsTables.stream().filter(t -> !forced.contains(t)).toList());
        assertEquals(Boolean.FALSE, jdbc.queryForObject(
                "select relrowsecurity from pg_class where relname = 'node_directory'", Boolean.class),
                "node_directory 不启用行级安全，供握手前解析租户");
        assertEquals(Boolean.FALSE, jdbc.queryForObject(
                "select relrowsecurity from pg_class where relname = 'account_activation'", Boolean.class),
                "account_activation 不启用行级安全，供登录前按令牌摘要查询");
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '6' and success = true", Integer.class));
    }

    @Test
    void nodeHasAgentAdvertiseAddrColumn() {
        List<String> columns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'node'", String.class);
        assertTrue(columns.contains("agent_advertise_addr"), "node.agent_advertise_addr 迁移未生效");
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "select success from flyway_schema_history where version = '27'", Boolean.class));
    }

    @Test
    void hostHasAgentStatusColumns() {
        List<String> columns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'host'", String.class);
        assertTrue(columns.containsAll(List.of("agent_status", "agent_last_seen_at", "agent_control_at")),
                "host Agent 状态列迁移未生效");
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "select success from flyway_schema_history where version = '28'", Boolean.class));
    }

    @Test
    void hostHasPublicIpsColumnAndGinIndex() {
        List<String> columns = jdbc.queryForList(
                "select column_name from information_schema.columns where table_name = 'host'", String.class);
        assertTrue(columns.contains("public_ips"), "host.public_ips 迁移未生效");
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "select success from flyway_schema_history where version = '29'", Boolean.class));
        Integer indexes = jdbc.queryForObject(
                "select count(*) from pg_indexes where tablename = 'host' and indexname = 'host_public_ips_idx'",
                Integer.class);
        assertEquals(1, indexes, "host_public_ips_idx GIN 索引未生效");
    }

    @Test
    void uuidv7SortsInInsertionOrder() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            UUID id = Ids.uuidv7();
            ids.add(id);
            jdbc.update("insert into tenant (id, name) values (?, ?)", id, "it-" + i);
        }
        List<UUID> sorted = jdbc.queryForList(
                "select id from tenant where name like 'it-%' order by id", UUID.class);
        assertEquals(ids, sorted);
    }
}
