package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-09 资产清单导入（D-09 / D-02）：模板下载、fixture 10 条预置差异四类比对、
 * 逐条冲突解决（调整记录/审计/优先级）、对象存储桶缺失项 upsert、越界与权限/归档/跨项目。
 */
class InventoryImportIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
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

    private ResponseEntity<JsonNode> upload(String projectId, String token, String filename, byte[] bytes) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        ByteArrayResource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", resource);
        return rest.exchange("/api/v1/projects/" + projectId + "/inventory-imports", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
    }

    private byte[] fixture() throws Exception {
        return Files.readAllBytes(Path.of("../../deploy/testlab/fixtures/asset-import-10-diff.csv"));
    }

    private UUID seedApplication(UUID tenant, UUID project, String name) {
        UUID id = UUID.randomUUID();
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "insert into application (id, tenant_id, project_id, name) values (?, ?, ?, ?)"
                        + " on conflict (project_id, name) do nothing", id, tenant, project, name));
        return TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForObject(
                "select id from application where project_id = ? and name = ?", UUID.class, project, name));
    }

    private void seedHost(UUID tenant, UUID project, String ip, String hostname, UUID appId,
                          String sources, String fieldSources) {
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "insert into host (id, tenant_id, project_id, ip, hostname, app_id, sources, flags, field_sources)"
                        + " values (?, ?, ?, ?::inet, ?, ?, ?::varchar[], '{}', ?::jsonb)",
                UUID.randomUUID(), tenant, project, ip, hostname, appId, sources, fieldSources));
    }

    @Test
    void templateDownloadValidationPermissionsAndArchived() throws Exception {
        Account manager = account("inv-validate");
        String projectId = createProject(manager, "导入校验项目");
        Account engineer = member(manager, projectId, "ENGINEER", "inv-validate-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "inv-validate-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "inv-validate-customer");
        Account outsider = account("inv-validate-outsider");
        UUID projectUuid = UUID.fromString(projectId);

        // 模板下载：需登录，返回 xlsx
        ResponseEntity<byte[]> template = rest.exchange("/api/v1/templates/inventory", HttpMethod.GET,
                new HttpEntity<>(bearer(engineer.token())), byte[].class);
        assertEquals(HttpStatus.OK, template.getStatusCode());
        assertTrue(template.getHeaders().getContentType().toString().contains("spreadsheetml"));
        assertTrue(template.getHeaders().getContentDisposition().getFilename().contains("cma-inventory-template.xlsx"));
        assertTrue(template.getBody() != null && template.getBody().length > 0);
        assertEquals('P', template.getBody()[0]);
        assertEquals('K', template.getBody()[1]);
        ResponseEntity<String> anonymousTemplate = rest.exchange("/api/v1/templates/inventory", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, anonymousTemplate.getStatusCode());

        // 非法格式/超限/空文件/仅表头 → 40003
        assertEquals(40003, upload(projectId, engineer.token(), "bad.txt", "abc".getBytes(StandardCharsets.UTF_8))
                .getBody().path("code").asInt());
        assertEquals(40003, upload(projectId, engineer.token(), "empty.csv", new byte[0])
                .getBody().path("code").asInt());
        assertEquals(40003, upload(projectId, engineer.token(), "header.csv",
                "IP,主机名,所属应用,业务负责人,环境,备注\n".getBytes(StandardCharsets.UTF_8))
                .getBody().path("code").asInt());
        StringBuilder big = new StringBuilder("IP,主机名,所属应用,业务负责人,环境,备注\n");
        for (int i = 1; i <= 2001; i++) {
            big.append("10.1.").append(i / 250).append('.').append((i % 250) + 1)
                    .append(",h-").append(i).append(",app,owner,生产,\n");
        }
        assertEquals(40003, upload(projectId, engineer.token(), "big.csv",
                big.toString().getBytes(StandardCharsets.UTF_8)).getBody().path("code").asInt());

        // 权限：仅交付工程师（TASK）
        for (Account denied : List.of(manager, architect, customer, outsider)) {
            assertEquals(40301, upload(projectId, denied.token(), "a.csv", fixture()).getBody().path("code").asInt());
        }
        assertEquals(40101, upload(projectId, null, "a.csv", fixture()).getBody().path("code").asInt());

        // 归档项目写操作 40302
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(40302, upload(projectId, engineer.token(), "a.csv", fixture()).getBody().path("code").asInt());
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("inventory_import", "project_id = ?", projectUuid)));
    }

    private HttpHeaders bearer(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    @Test
    void fixture10DiffApplyConflictsBucketsAndAudit() throws Exception {
        Account manager = account("inv-apply");
        String projectId = createProject(manager, "导入合并项目");
        Account engineer = member(manager, projectId, "ENGINEER", "inv-apply-engineer");
        UUID tenant = manager.tenantId();
        UUID project = UUID.fromString(projectId);
        UUID coreApp = seedApplication(tenant, project, "核心交易");
        UUID monitorApp = seedApplication(tenant, project, "监控");
        for (int i = 11; i <= 14; i++) {
            seedHost(tenant, project, "172.30.0." + i, "cma-lab-linux-" + i, coreApp, "{ssh}", "{}");
        }
        for (int i = 15; i <= 18; i++) {
            seedHost(tenant, project, "172.30.0." + i, "collected-" + i, coreApp, "{agent}",
                    "{\"hostname\":\"agent\",\"app_id\":\"agent\"}");
        }
        seedHost(tenant, project, "172.30.0.91", "extra-91", monitorApp, "{ssh}", "{}");
        seedHost(tenant, project, "172.30.0.92", "extra-92", monitorApp, "{ssh}", "{}");

        // 上传含 10 条预置差异的 fixture
        ResponseEntity<JsonNode> uploaded = upload(projectId, engineer.token(),
                "asset-import-10-diff.csv", fixture());
        assertEquals(HttpStatus.OK, uploaded.getStatusCode(), String.valueOf(uploaded.getBody()));
        JsonNode summary = uploaded.getBody().path("data");
        String importId = summary.path("id").asText();
        assertEquals("pending", summary.path("status").asText());
        assertEquals(10, summary.path("totalRows").asInt());
        assertEquals(4, summary.path("matchedCount").asInt());
        assertEquals(2, summary.path("uncollectedCount").asInt());
        assertEquals(2, summary.path("extraCount").asInt());
        assertEquals(4, summary.path("conflictCount").asInt());
        assertEquals(0, summary.path("bucketRowCount").asInt());
        assertEquals(4, summary.path("matched").size());
        assertEquals(2, summary.path("uncollected").size());
        assertEquals(2, summary.path("extra").size());
        assertEquals(4, summary.path("conflicts").size());
        assertEquals(1, TenantContext.callAs(tenant.toString(), null,
                () -> countRows("inventory_import", "project_id = ? and status = 'pending'", project)));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'INVENTORY_IMPORT'", project));

        // 冲突选择非法值返回 40001（字段定位 decisions），且不改变批次状态
        ResponseEntity<JsonNode> invalidChoice = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/inventory-imports/" + importId + "/apply",
                engineer.token(), Map.of("decisions",
                        List.of(Map.of("key", "row-6", "field", "hostname", "choice", "other"))));
        assertEquals(HttpStatus.BAD_REQUEST, invalidChoice.getStatusCode());
        assertEquals(40001, invalidChoice.getBody().path("code").asInt());
        assertEquals("decisions", invalidChoice.getBody().path("data").get(0).path("field").asText());

        // 逐条冲突选择：row-6（172.30.0.15）hostname 与 app_name 选 import，其余默认 collected
        List<Map<String, String>> decisions = new ArrayList<>();
        decisions.add(Map.of("key", "row-6", "field", "hostname", "choice", "import"));
        decisions.add(Map.of("key", "row-6", "field", "app_name", "choice", "import"));
        decisions.add(Map.of("key", "row-7", "field", "hostname", "choice", "collected"));
        ResponseEntity<JsonNode> applied = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/inventory-imports/" + importId + "/apply",
                engineer.token(), Map.of("decisions", decisions));
        assertEquals(HttpStatus.OK, applied.getStatusCode(), String.valueOf(applied.getBody()));
        JsonNode applyResult = applied.getBody().path("data");
        assertEquals("applied", applyResult.path("status").asText());
        assertEquals(2, applyResult.path("createdHosts").asInt());
        assertEquals(2, applyResult.path("flaggedExtra").asInt());
        assertEquals(8, applyResult.path("resolvedConflicts").asInt());
        assertEquals(0, applyResult.path("importedBuckets").asInt());

        // 清单有未采集：新建主机 + 未采集标记 + 自动创建应用 + import 快照
        Map<String, Object> created = TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForMap(
                "select h.hostname, h.flags, h.sources, a.name as app_name"
                        + " from host h left join application a on a.id = h.app_id"
                        + " where h.project_id = ? and h.ip = '172.30.0.201'::inet", project));
        assertEquals("new-host-201", created.get("hostname"));
        assertTrue(String.valueOf(created.get("flags")).contains("未采集"));
        assertTrue(String.valueOf(created.get("sources")).contains("import"));
        assertEquals("数据分析", created.get("app_name"));
        assertEquals(1, TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForObject(
                "select count(*) from host_snapshot hs join host h on h.id = hs.host_id"
                        + " where h.project_id = ? and h.ip = '172.30.0.201'::inet and hs.source = 'import'",
                Integer.class, project)));

        // 已采集清单无：标记 清单外
        Map<String, Object> extra = TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForMap(
                "select flags from host where project_id = ? and ip = '172.30.0.91'::inet", project));
        assertTrue(String.valueOf(extra.get("flags")).contains("清单外"));

        // 冲突选择 import：覆盖字段并记录 field_sources=import
        Map<String, Object> chosen = TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForMap(
                "select h.hostname, a.name as app_name, h.field_sources::text as fs"
                        + " from host h left join application a on a.id = h.app_id"
                        + " where h.project_id = ? and h.ip = '172.30.0.15'::inet", project));
        assertEquals("legacy-host-15", chosen.get("hostname"));
        assertEquals("客户门户", chosen.get("app_name"));
        assertTrue(String.valueOf(chosen.get("fs")).contains("\"hostname\": \"import\"")
                || String.valueOf(chosen.get("fs")).contains("\"hostname\":\"import\""));

        // 冲突默认 collected：import 不覆盖更高优先级（agent）字段
        Map<String, Object> kept = TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForMap(
                "select h.hostname, a.name as app_name from host h left join application a on a.id = h.app_id"
                        + " where h.project_id = ? and h.ip = '172.30.0.16'::inet", project));
        assertEquals("collected-16", kept.get("hostname"));
        assertEquals("核心交易", kept.get("app_name"));

        // 调整记录 8 条（import 2 + collected 6）与审计
        assertEquals(8, TenantContext.callAs(tenant.toString(), null,
                () -> countRows("inventory_adjustment", "project_id = ? and import_id = ?",
                        project, UUID.fromString(importId))));
        assertEquals(2, TenantContext.callAs(tenant.toString(), null, () -> countRows("inventory_adjustment",
                "project_id = ? and import_id = ? and chosen_source = 'import'", project, UUID.fromString(importId))));
        assertEquals(6, TenantContext.callAs(tenant.toString(), null, () -> countRows("inventory_adjustment",
                "project_id = ? and import_id = ? and chosen_source = 'collected'", project, UUID.fromString(importId))));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'INVENTORY_IMPORT_APPLY'", project));
        assertEquals("applied", TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForObject(
                "select status from inventory_import where id = ?", String.class, UUID.fromString(importId))));

        // 重复确认被拒；跨项目 apply 返回 40401；非成员 40301
        assertEquals(40001, call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/inventory-imports/" + importId + "/apply",
                engineer.token(), Map.of("decisions", List.of())).getBody().path("code").asInt());
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "inv-apply-other");
        assertEquals(40401, call(HttpMethod.POST,
                "/api/v1/projects/" + otherProjectId + "/inventory-imports/" + importId + "/apply",
                otherEngineer.token(), Map.of("decisions", List.of())).getBody().path("code").asInt());
        Account outsider = account("inv-apply-outsider");
        assertEquals(40301, call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/inventory-imports/" + importId + "/apply",
                outsider.token(), Map.of("decisions", List.of())).getBody().path("code").asInt());
    }

    @Test
    void bucketMissingItemsImportUpsertsExistingCloudResource() throws Exception {
        Account manager = account("inv-bucket");
        String projectId = createProject(manager, "桶缺失项导入项目");
        Account engineer = member(manager, projectId, "ENGINEER", "inv-bucket-engineer");
        UUID tenant = manager.tenantId();
        UUID project = UUID.fromString(projectId);

        // 已同步的云 API 桶记录（resource_id = 桶名），导入应 upsert 同一行
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "insert into cloud_resource (id, tenant_id, project_id, provider, region, resource_kind,"
                        + " resource_id, name, payload, synced_at)"
                        + " values (?, ?, ?, 'tencent', 'ap-guangzhou', 'bucket', 'cos-bucket-1', 'cos-bucket-1',"
                        + " '{\"source\":\"cloud_api\"}'::jsonb, now())",
                UUID.randomUUID(), tenant, project));
        String csv = "厂商,地域,桶名称,对象数,容量(字节),存储类型\n"
                + "tencent,ap-guangzhou,cos-bucket-1,123,456789,STANDARD\n";
        ResponseEntity<JsonNode> uploaded = upload(projectId, engineer.token(), "buckets.csv",
                csv.getBytes(StandardCharsets.UTF_8));
        assertEquals(HttpStatus.OK, uploaded.getStatusCode(), String.valueOf(uploaded.getBody()));
        JsonNode summary = uploaded.getBody().path("data");
        assertEquals(0, summary.path("totalRows").asInt());
        assertEquals(1, summary.path("bucketRowCount").asInt());
        String importId = summary.path("id").asText();

        ResponseEntity<JsonNode> applied = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/inventory-imports/" + importId + "/apply",
                engineer.token(), Map.of("decisions", List.of()));
        assertEquals(HttpStatus.OK, applied.getStatusCode(), String.valueOf(applied.getBody()));
        assertEquals(1, applied.getBody().path("data").path("importedBuckets").asInt());
        assertEquals(0, applied.getBody().path("data").path("createdHosts").asInt());

        Map<String, Object> row = TenantContext.callAs(tenant.toString(), null, () -> jdbc.queryForMap(
                "select resource_id, payload::text as payload from cloud_resource"
                        + " where project_id = ? and provider = 'tencent' and resource_kind = 'bucket'", project));
        assertEquals("cos-bucket-1", row.get("resource_id"));
        String payload = String.valueOf(row.get("payload"));
        assertTrue(payload.contains("\"object_count\": 123") || payload.contains("\"object_count\":123"), payload);
        assertTrue(payload.contains("\"size_bytes\": 456789") || payload.contains("\"size_bytes\":456789"), payload);
        assertTrue(payload.contains("STANDARD"), payload);
        assertTrue(payload.contains("customer_import"), payload);
        assertEquals(1, TenantContext.callAs(tenant.toString(), null,
                () -> countRows("cloud_resource", "project_id = ? and resource_kind = 'bucket'", project)));

        ResponseEntity<JsonNode> listed = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-resources?provider=tencent&resourceKind=bucket",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, listed.getStatusCode());
        assertEquals(1, listed.getBody().path("data").size());
        assertTrue(listed.getBody().path("data").get(0).path("payloadJson").asText().contains("STANDARD"));
    }

    private int countRows(String table, String where, Object... args) {
        Integer count = jdbc.queryForObject("select count(*) from " + table + " where " + where, Integer.class, args);
        return count == null ? 0 : count;
    }
}
