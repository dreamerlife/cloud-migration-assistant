package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-11 资源清单后端：主机分页筛选（关键字/来源/应用/标签）、详情（来源/字段来源/中间件/进程与端口）、
 * 筛选项、权限与跨项目/跨租户隔离、客户仅定版口径、归档只读，以及 2000 台主机列表加载 ≤ 2 秒。
 */
class HostQueryIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;

    private record Account(UUID tenantId, UUID userId, String email, String token) {}

    private Account account(String label) {
        UUID tenantId = UUID.randomUUID();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        return user(tenantId, label);
    }

    private Account user(UUID tenantId, String label) {
        UUID userId = UUID.randomUUID();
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

    private ResponseEntity<JsonNode> callUri(HttpMethod method, URI uri, String token, Object body) {
        HttpHeaders headers = jsonHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(uri, method, new HttpEntity<>(body, headers), JsonNode.class);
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

    private String hostsPath(String projectId) {
        return "/api/v1/projects/" + projectId + "/hosts";
    }

    private UUID insertHost(UUID tenantId, UUID projectId, String hostname, String ip, String osName, int vcpu,
                            int memGb, UUID appId, String sources, String flags, String roles, String fieldSources) {
        UUID id = Ids.uuidv7();
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, vcpu, mem_gb,"
                        + " app_id, sources, flags, roles, field_sources, updated_at)"
                        + " values (?, ?, ?, ?::inet, ?, ?, '1.0', ?, ?, ?, ?::varchar(16)[], ?::varchar(32)[],"
                        + " ?::varchar(16)[], ?::jsonb, now())",
                id, tenantId, projectId, ip, hostname, osName, vcpu, memGb, appId, sources, flags, roles,
                fieldSources));
        return id;
    }

    private UUID insertApplication(UUID tenantId, UUID projectId, String name) {
        UUID id = Ids.uuidv7();
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "insert into application (id, tenant_id, project_id, name) values (?, ?, ?, ?)",
                id, tenantId, projectId, name));
        return id;
    }

    @Test
    void listAndDetailExposeCloudPublicIps() {
        Account manager = account("host-public-ips");
        String project = createProject(manager, "公网地址展示");
        UUID tenant = manager.tenantId();
        UUID projectId = UUID.fromString(project);
        UUID host = insertHost(tenant, projectId, "ecs-pub", "10.2.0.5", "linux", 2, 4, null,
                "{cloud_api}", "{}", "{}", "{}");
        insertHost(tenant, projectId, "ecs-priv", "10.2.0.6", "linux", 2, 4, null, "{ssh}", "{}", "{}", "{}");
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "update host set public_ips = '{47.3.4.5,47.3.4.6}'::inet[] where id = ?", host));

        JsonNode page = call(HttpMethod.GET, hostsPath(project) + "?keyword=ecs-pub", manager.token(), null)
                .getBody().path("data");
        assertEquals(1, page.path("total").asInt());
        JsonNode row = page.path("items").get(0);
        assertEquals(List.of("47.3.4.5", "47.3.4.6"), ipList(row.path("publicIps")));
        JsonNode detail = call(HttpMethod.GET, hostsPath(project) + "/" + host, manager.token(), null)
                .getBody().path("data").path("host");
        assertEquals(row.path("publicIps"), detail.path("publicIps"));

        JsonNode priv = call(HttpMethod.GET, hostsPath(project) + "?keyword=ecs-priv", manager.token(), null)
                .getBody().path("data").path("items").get(0);
        assertTrue(priv.path("publicIps").isEmpty());
    }

    private static List<String> ipList(JsonNode array) {
        return java.util.stream.StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }

    @Test
    void filtersCurrentCloudAndAgentStatusIndependentlyAcrossPages() {
        Account manager = account("host-status");
        String project = createProject(manager, "主机状态");
        UUID tenant = manager.tenantId();
        UUID projectId = UUID.fromString(project);
        UUID host = insertHost(tenant, projectId, "mixed", "10.1.0.8", "linux", 2, 4, null,
                "{agent,cloud_api}", "{}", "{}", "{}");
        insertHost(tenant, projectId, "local", "10.1.0.9", "linux", 2, 4, null, "{ssh}", "{}", "{}", "{}");
        TenantContext.runAs(tenant.toString(), null, () -> {
            jdbc.update("update host set agent_status = 'installed' where tenant_id = ? and id = ?", tenant, host);
            String sql = "insert into host_snapshot (id, tenant_id, host_id, source, collected_at, payload)"
                    + " values (?, ?, ?, ?, now() - (? * interval '1 hour'), ?::jsonb)";
            jdbc.update(sql, Ids.uuidv7(), tenant, host, "cloud_api", 1, "{\"cloud\":{\"status\":\"SHUTOFF\"}}");
            jdbc.update(sql, Ids.uuidv7(), tenant, host, "cloud_api", 2, "{\"cloud\":{\"status\":\"ACTIVE\"}}");
            jdbc.update(sql, Ids.uuidv7(), tenant, host, "agent", 0, "{}");
        });
        String path = hostsPath(project);
        String filter = "?powerStatus=stopped&agentStatus=installed&size=1";
        JsonNode page = call(HttpMethod.GET, path + filter, manager.token(), null).getBody().path("data");
        assertEquals(1, page.path("total").asInt());
        JsonNode row = page.path("items").get(0);
        assertEquals("stopped", row.path("powerStatus").asText());
        assertEquals("installed", row.path("agentStatus").asText());
        assertTrue(row.path("powerStatusAt").isTextual());
        JsonNode detail = call(HttpMethod.GET, path + "/" + host, manager.token(), null)
                .getBody().path("data").path("host");
        assertEquals(row, detail);
        JsonNode next = call(HttpMethod.GET, path + filter + "&page=2", manager.token(), null)
                .getBody().path("data");
        assertEquals(1, next.path("total").asInt());
        assertTrue(next.path("items").isEmpty());
        assertEquals(0, call(HttpMethod.GET, path + "?powerStatus=running", manager.token(), null)
                .getBody().path("data").path("total").asInt());
        assertEquals(1, call(HttpMethod.GET, path + "?powerStatus=none&agentStatus=none", manager.token(), null)
                .getBody().path("data").path("total").asInt());
    }

    @Test
    void lists2000HostsWithFiltersWithinTwoSeconds() {
        Account manager = account("hosts");
        String projectId = createProject(manager, "资源清单项目");
        Account engineer = member(manager, projectId, "ENGINEER", "hosts-engineer");
        UUID projectUuid = UUID.fromString(projectId);
        UUID appId = insertApplication(manager.tenantId(), projectUuid, "核心系统");

        TenantContext.runAs(manager.tenantId().toString(), null, () -> {
            String sql = "insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, vcpu,"
                    + " mem_gb, app_id, sources, flags, roles, field_sources, updated_at)"
                    + " values (?, ?, ?, ?::inet, ?, ?, '1.0', ?, ?, ?, ?::varchar(16)[], ?::varchar(32)[],"
                    + " ?::varchar(16)[], ?::jsonb, now())";
            jdbc.batchUpdate(sql, new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    ps.setObject(1, Ids.uuidv7());
                    ps.setObject(2, manager.tenantId());
                    ps.setObject(3, projectUuid);
                    ps.setString(4, "10.1." + (i / 250) + "." + (i % 250 + 1));
                    ps.setString(5, String.format("host-%04d", i + 1));
                    ps.setString(6, i % 2 == 0 ? "centos" : "ubuntu");
                    ps.setInt(7, 4);
                    ps.setInt(8, 8);
                    ps.setObject(9, i < 100 ? appId : null);
                    ps.setString(10, i < 500 ? "{ssh}" : i < 1000 ? "{ssh,agent}" : i < 1500 ? "{winrm}"
                            : "{import}");
                    ps.setString(11, i % 10 == 0 ? "{闲置}" : "{}");
                    ps.setString(12, i % 3 == 0 ? "{database}" : "{}");
                    ps.setString(13, "{\"os_name\":\"ssh\"}");
                }

                @Override
                public int getBatchSize() {
                    return 2000;
                }
            });
        });

        // 预热一次后连续测 3 次，取最大值校验 ≤ 2 秒
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, hostsPath(projectId) + "?page=1&size=20",
                engineer.token(), null).getStatusCode());
        long maxMillis = 0;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            ResponseEntity<JsonNode> res = call(HttpMethod.GET, hostsPath(projectId) + "?page=1&size=20",
                    engineer.token(), null);
            maxMillis = Math.max(maxMillis, (System.nanoTime() - start) / 1_000_000);
            assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
            assertEquals(2000, res.getBody().path("data").path("total").asInt());
            assertEquals(20, res.getBody().path("data").path("items").size());
        }
        assertTrue(maxMillis <= 2000, "2000 台主机列表加载耗时 " + maxMillis + "ms 超过 2 秒");

        JsonNode all = call(HttpMethod.GET, hostsPath(projectId) + "?page=1&size=20", engineer.token(), null)
                .getBody().path("data");
        JsonNode first = all.path("items").get(0);
        assertEquals("host-2000", first.path("hostname").asText());
        assertEquals(2000, all.path("total").asInt());

        assertEquals(1, call(HttpMethod.GET, hostsPath(projectId) + "?keyword=host-1999", engineer.token(), null)
                .getBody().path("data").path("total").asInt());
        assertEquals(500, call(HttpMethod.GET, hostsPath(projectId) + "?source=agent", engineer.token(), null)
                .getBody().path("data").path("total").asInt());
        assertEquals(100, call(HttpMethod.GET, hostsPath(projectId) + "?appId=" + appId, engineer.token(), null)
                .getBody().path("data").path("total").asInt());
        URI tagUri = UriComponentsBuilder.fromUriString("http://localhost:" + port + hostsPath(projectId))
                .queryParam("tag", "闲置").build().encode().toUri();
        assertEquals(200, callUri(HttpMethod.GET, tagUri, engineer.token(), null)
                .getBody().path("data").path("total").asInt());
        assertEquals(40001, call(HttpMethod.GET, hostsPath(projectId) + "?source=bogus", engineer.token(), null)
                .getBody().path("code").asInt());

        JsonNode filters = call(HttpMethod.GET, hostsPath(projectId) + "/filters", engineer.token(), null)
                .getBody().path("data");
        assertEquals("核心系统", filters.path("applications").get(0).path("name").asText());
        assertTrue(filters.path("sources").toString().contains("agent"));
        assertEquals("闲置", filters.path("tags").get(0).asText());
    }

    @Test
    void returnsHostDetailWithSourcesMiddlewareProcessesAndPorts() {
        Account manager = account("detail");
        String projectId = createProject(manager, "主机详情项目");
        Account engineer = member(manager, projectId, "ENGINEER", "detail-engineer");
        UUID projectUuid = UUID.fromString(projectId);
        UUID appId = insertApplication(manager.tenantId(), projectUuid, "核心系统");
        UUID hostId = insertHost(manager.tenantId(), projectUuid, "db-01", "10.0.0.5", "centos", 8, 16,
                appId, "{agent,ssh}", "{闲置}", "{database,web}",
                "{\"os_name\":\"ssh\",\"vcpu\":\"agent\",\"hostname\":\"agent\"}");
        String payload = "{\"schema_version\":1,\"source\":\"ssh\","
                + "\"software\":{\"processes\":[{\"pid\":300,\"user\":\"mysql\",\"comm\":\"mysqld\","
                + "\"args\":\"/usr/sbin/mysqld\"}]},"
                + "\"network\":{\"listening_ports\":[{\"protocol\":\"tcp\",\"address\":\"0.0.0.0\",\"port\":3306,"
                + "\"process\":\"mysqld\",\"pid\":300}]},"
                + "\"resources\":{\"disks\":[{\"name\":\"sda\",\"type\":\"disk\",\"model\":\"Virtual Disk\","
                + "\"size_bytes\":42949672960,\"rotational\":true,\"mountpoint\":null}],"
                + "\"partitions\":[{\"device\":\"/dev/sda2\",\"mountpoint\":\"/\",\"fstype\":\"xfs\","
                + "\"size_bytes\":41875931136,\"used_bytes\":10485760000,\"available_bytes\":31390171136}]}}";
        TenantContext.runAs(manager.tenantId().toString(), null, () -> {
            jdbc.update("insert into host_snapshot (id, tenant_id, host_id, source, collected_at, payload)"
                            + " values (?, ?, ?, 'import', now(), '{\"system\":{\"hostname\":\"db-01\"}}'::jsonb)",
                    Ids.uuidv7(), manager.tenantId(), hostId);
            jdbc.update("insert into host_snapshot (id, tenant_id, host_id, source, collected_at, payload)"
                            + " values (?, ?, ?, 'ssh', now(), ?::jsonb)",
                    Ids.uuidv7(), manager.tenantId(), hostId, payload);
            jdbc.update("insert into host_middleware (id, tenant_id, project_id, host_id, type, version,"
                            + " instance_key, evidence, detected_at) values (?, ?, ?, ?, 'mysql', '8.0.36', 'pid:300',"
                            + " ?::jsonb, now())",
                    Ids.uuidv7(), manager.tenantId(), projectUuid, hostId,
                    "{\"processName\":\"mysqld\",\"pid\":300,\"ports\":[3306],\"versionSource\":\"package\","
                            + "\"path\":null}");
        });

        ResponseEntity<JsonNode> res = call(HttpMethod.GET, hostsPath(projectId) + "/" + hostId,
                engineer.token(), null);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        JsonNode data = res.getBody().path("data");
        JsonNode host = data.path("host");
        assertEquals("db-01", host.path("hostname").asText());
        assertEquals("10.0.0.5", host.path("ip").asText());
        assertEquals("核心系统", host.path("appName").asText());
        assertEquals("agent,ssh", String.join(",", toList(host.path("sources"))));
        assertEquals("闲置", host.path("flags").get(0).asText());
        assertEquals("database,web", String.join(",", toList(host.path("roles"))));
        assertEquals("ssh", host.path("fieldSources").path("os_name").asText());
        assertEquals("agent", host.path("fieldSources").path("vcpu").asText());

        JsonNode middleware = data.path("middleware").get(0);
        assertEquals("mysql", middleware.path("type").asText());
        assertEquals("8.0.36", middleware.path("version").asText());
        assertEquals("mysqld", middleware.path("evidence").path("processName").asText());

        JsonNode process = data.path("processes").get(0);
        assertEquals(300, process.path("pid").asInt());
        assertEquals("mysql", process.path("user").asText());
        assertEquals("mysqld", process.path("comm").asText());

        JsonNode port = data.path("ports").get(0);
        assertEquals("tcp", port.path("protocol").asText());
        assertEquals("0.0.0.0", port.path("address").asText());
        assertEquals(3306, port.path("port").asInt());
        assertEquals("mysqld", port.path("process").asText());

        JsonNode disk = data.path("disks").get(0);
        assertEquals("sda", disk.path("name").asText());
        assertEquals("disk", disk.path("type").asText());
        assertEquals("Virtual Disk", disk.path("model").asText());
        assertEquals(42949672960L, disk.path("sizeBytes").asLong());
        assertTrue(disk.path("rotational").asBoolean());
        assertTrue(disk.path("mountpoint").isNull());

        JsonNode partition = data.path("partitions").get(0);
        assertEquals("/dev/sda2", partition.path("device").asText());
        assertEquals("/", partition.path("mountpoint").asText());
        assertEquals("xfs", partition.path("fstype").asText());
        assertEquals(41875931136L, partition.path("sizeBytes").asLong());
        assertEquals(10485760000L, partition.path("usedBytes").asLong());
        assertEquals(31390171136L, partition.path("availableBytes").asLong());
    }

    @Test
    void enforcesPermissionsCustomerFrozenProjectIsolationAndArchivedRead() {
        Account manager = account("perm");
        String projectA = createProject(manager, "权限项目A");
        String projectB = createProject(manager, "权限项目B");
        Account engineerA = member(manager, projectA, "ENGINEER", "perm-engineer-a");
        Account engineerB = member(manager, projectB, "ENGINEER", "perm-engineer-b");
        Account customer = member(manager, projectA, "CUSTOMER", "perm-customer");
        Account outsider = account("perm-outsider");
        UUID hostA = insertHost(manager.tenantId(), UUID.fromString(projectA), "host-a", "10.0.0.8", "ubuntu",
                2, 4, null, "{ssh}", "{}", "{app}", "{}");

        assertEquals(HttpStatus.OK, call(HttpMethod.GET, hostsPath(projectA), engineerA.token(), null)
                .getStatusCode());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, hostsPath(projectA) + "/" + hostA, engineerA.token(),
                null).getStatusCode());

        assertEquals(40303, call(HttpMethod.GET, hostsPath(projectA), customer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40303, call(HttpMethod.GET, hostsPath(projectA) + "/" + hostA, customer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40303, call(HttpMethod.GET, hostsPath(projectA) + "/filters", customer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, hostsPath(projectA), outsider.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40101, call(HttpMethod.GET, hostsPath(projectA), null, null)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, hostsPath(projectA), engineerB.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40401, call(HttpMethod.GET, hostsPath(projectB) + "/" + hostA, engineerB.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40401, call(HttpMethod.GET, hostsPath(projectA) + "/" + UUID.randomUUID(), engineerA.token(),
                null).getBody().path("code").asInt());

        // 归档项目仍可只读查看资源清单
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectA + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, hostsPath(projectA), engineerA.token(), null)
                .getStatusCode());
    }

    private static List<String> toList(JsonNode array) {
        List<String> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
