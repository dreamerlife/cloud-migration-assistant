package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.perf.infra.MetricPartitionMaintainer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-16 主机性能曲线接口：7/14/30 天窗口、指标筛选、avg/p95/peak 与曲线一致、
 * T3-14 缺失时段检测与补采闭合、VIEW/客户 40303/非成员 40301/跨项目 40401/归档只读。
 */
class HostMetricsIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Autowired
    private MetricPartitionMaintainer partitionMaintainer;

    private record Account(UUID tenantId, UUID userId, String email, String token) {}

    private Account account(String label) {
        UUID tenantId = Ids.uuidv7();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        return user(tenantId, label);
    }

    private Account user(UUID tenantId, String label) {
        UUID userId = Ids.uuidv7();
        String email = label + "-" + UUID.randomUUID() + "@example.com";
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户-" + label, passwordVerifier.encode(PASSWORD));
        return new Account(tenantId, userId, email, login(email, PASSWORD));
    }

    private String login(String email, String password) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", password);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders()), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("accessToken").asText();
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = jsonHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String createProject(Account manager, String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("customer", "客户");
        body.put("clouds", List.of("aliyun"));
        body.put("startDate", "2026-01-01");
        body.put("endDate", "2026-06-30");
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects", manager.token(), body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("id").asText();
    }

    private Account member(Account manager, String projectId, String role, String label) {
        Account account = user(manager.tenantId(), label);
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members",
                manager.token(), Map.of("email", account.email(), "roles", List.of(role)));
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return account;
    }

    private UUID insertHost(UUID tenantId, UUID projectId, String ip, String hostname) {
        UUID id = Ids.uuidv7();
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, vcpu, mem_gb,"
                        + " sources, flags, roles, field_sources, updated_at)"
                        + " values (?, ?, ?, ?::inet, ?, 'ubuntu', '24.04', 4, 8, '{agent}'::varchar(16)[],"
                        + " '{闲置}'::varchar(32)[], '{}'::varchar(16)[], '{}'::jsonb, now())",
                id, tenantId, projectId, ip, hostname));
        return id;
    }

    private void insertPoint(UUID tenantId, UUID hostId, String metric, Instant ts, double avg, double max) {
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(ts, ZoneOffset.UTC));
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, ?, ?)"
                        + " on conflict (tenant_id, host_id, metric, ts) do update set avg = excluded.avg, max = excluded.max",
                tenantId, hostId, metric, Timestamp.from(ts), avg, max));
    }

    @Test
    void returnsSeriesStatsAndGapsWithPermissionAndScopeGuards() {
        Account manager = account("metrics");
        String projectId = createProject(manager, "性能项目");
        UUID projectUuid = UUID.fromString(projectId);
        Account engineer = member(manager, projectId, "ENGINEER", "metrics-engineer");
        Account customer = member(manager, projectId, "CUSTOMER", "metrics-customer");
        Account outsider = user(manager.tenantId(), "metrics-outsider");
        UUID hostId = insertHost(manager.tenantId(), projectUuid, "10.60.0.1", "metrics-host");

        // PostgreSQL timestamptz 精度为微秒，测试时间基准截断到微秒以保证期望值与入库回读一致
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant t0 = now.minus(java.time.Duration.ofHours(3));
        Instant t1 = t0.plusSeconds(60);
        Instant t2 = t1.plusSeconds(60);
        Instant t3 = t2.plus(java.time.Duration.ofHours(2));
        Instant t4 = t3.plusSeconds(60);
        double[][] cpu = {{10, 12}, {20, 22}, {30, 32}, {40, 42}, {50, 52}};
        Instant[] ts = {t0, t1, t2, t3, t4};
        for (int i = 0; i < ts.length; i++) {
            insertPoint(manager.tenantId(), hostId, "cpu", ts[i], cpu[i][0], cpu[i][1]);
        }
        insertPoint(manager.tenantId(), hostId, "mem", t0, 5, 6);

        String base = "/api/v1/projects/" + projectId + "/hosts/" + hostId + "/metrics";
        ResponseEntity<JsonNode> res = call(HttpMethod.GET, base + "?days=7&metrics=cpu,mem",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        JsonNode data = res.getBody().path("data");
        assertEquals(hostId.toString(), data.path("hostId").asText());
        assertEquals(7, data.path("days").asInt());
        assertEquals("cpu", data.path("series").get(0).path("metric").asText());
        assertEquals(5, data.path("series").get(0).path("points").size());
        assertEquals(10.0, data.path("series").get(0).path("points").get(0).path("avg").asDouble(), 1e-9);
        assertEquals("mem", data.path("series").get(1).path("metric").asText());
        JsonNode cpuStat = data.path("stats").get(0);
        assertEquals("cpu", cpuStat.path("metric").asText());
        assertEquals(7, cpuStat.path("windowDays").asInt());
        assertEquals(30.0, cpuStat.path("avg").asDouble(), 1e-9);
        assertEquals(48.0, cpuStat.path("p95").asDouble(), 1e-9);
        assertEquals(52.0, cpuStat.path("peak").asDouble(), 1e-9);
        assertEquals(1, data.path("gaps").size());
        assertEquals(t2.toString(), data.path("gaps").get(0).path("startTs").asText());
        assertEquals(t3.toString(), data.path("gaps").get(0).path("endTs").asText());

        // 默认 14 天与不传 metrics 返回全部 9 类指标
        ResponseEntity<JsonNode> all = call(HttpMethod.GET, base + "?days=14", engineer.token(), null);
        assertEquals(HttpStatus.OK, all.getStatusCode(), String.valueOf(all.getBody()));
        assertEquals(14, all.getBody().path("data").path("days").asInt());
        assertEquals(9, all.getBody().path("data").path("series").size());

        // 参数非法 40001 且带字段定位
        ResponseEntity<JsonNode> badDays = call(HttpMethod.GET, base + "?days=10", engineer.token(), null);
        assertEquals(HttpStatus.BAD_REQUEST, badDays.getStatusCode());
        assertEquals(40001, badDays.getBody().path("code").asInt());
        assertEquals("days", badDays.getBody().path("data").get(0).path("field").asText());
        ResponseEntity<JsonNode> badMetric = call(HttpMethod.GET, base + "?metrics=cpu,unknown",
                engineer.token(), null);
        assertEquals(HttpStatus.BAD_REQUEST, badMetric.getStatusCode());
        assertEquals("metrics", badMetric.getBody().path("data").get(0).path("field").asText());

        // 权限与范围：非成员 40301，客户角色 40303，跨项目 40401
        assertEquals(40301, call(HttpMethod.GET, base, outsider.token(), null).getBody().path("code").asInt());
        assertEquals(40303, call(HttpMethod.GET, base, customer.token(), null).getBody().path("code").asInt());
        String otherProject = createProject(manager, "另一项目");
        UUID otherHost = insertHost(manager.tenantId(), UUID.fromString(otherProject), "10.60.0.2", "other");
        ResponseEntity<JsonNode> cross = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/hosts/" + otherHost + "/metrics", engineer.token(), null);
        assertEquals(HttpStatus.NOT_FOUND, cross.getStatusCode());
        assertEquals(40401, cross.getBody().path("code").asInt());

        // 补采补齐缺口后重查应闭合清除
        insertPoint(manager.tenantId(), hostId, "cpu", t2.plus(java.time.Duration.ofHours(1)), 35, 36);
        ResponseEntity<JsonNode> filled = call(HttpMethod.GET, base + "?days=7&metrics=cpu",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, filled.getStatusCode(), String.valueOf(filled.getBody()));
        assertTrue(filled.getBody().path("data").path("gaps").isEmpty());

        // 归档项目只读可查
        TenantContext.runAs(manager.tenantId().toString(), null, () -> jdbc.update(
                "update project set status = 'archived' where id = ?", projectUuid));
        ResponseEntity<JsonNode> archived = call(HttpMethod.GET, base + "?days=7&metrics=cpu",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, archived.getStatusCode(), String.valueOf(archived.getBody()));
        assertEquals(0, archived.getBody().path("code").asInt());
    }
}
