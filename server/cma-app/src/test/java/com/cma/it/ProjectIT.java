package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-04 项目（需求 PJ-01、PJ-02）：
 * 创建（创建人成为项目经理）、列表、详情、编辑、归档（写接口 40302、停止采集任务）、取消归档。
 */
class ProjectIT extends IntegrationTestBase {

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
        UUID userId = UUID.randomUUID();
        String email = label + "-" + UUID.randomUUID() + "@example.com";
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户-" + label, passwordVerifier.encode(PASSWORD));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", PASSWORD);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return new Account(tenantId, userId, email, res.getBody().path("data").path("accessToken").asText());
    }

    private static Map<String, Object> projectBody(String name, List<String> clouds, String start, String end) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("customer", "客户");
        body.put("clouds", clouds);
        body.put("startDate", start);
        body.put("endDate", end);
        return body;
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode createProject(Account account, String name) {
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects", account.token(),
                projectBody(name, List.of("aliyun", "ctyun"), "2026-01-01", "2026-06-30"));
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data");
    }

    @Test
    void creatorBecomesProjectManager() {
        Account account = account("create");

        JsonNode data = createProject(account, "创建项目");

        assertEquals("PM", data.path("roles").get(0).asText());
        assertEquals("active", data.path("status").asText());
        assertEquals(180, data.path("retentionDays").asInt());
        assertEquals(List.of("aliyun", "ctyun"), toList(data.path("clouds")));
        String role = TenantContext.callAs(account.tenantId().toString(), null,
                () -> jdbc.queryForObject("select roles[1] from member where project_id = ? and user_id = ?",
                        String.class, UUID.fromString(data.path("id").asText()), account.userId()));
        assertEquals("PM", role);
    }

    @Test
    void listReturnsOnlyMemberProjects() {
        Account owner = account("list-owner");
        Account other = account("list-other");
        JsonNode project = createProject(owner, "列表项目");

        JsonNode ownerList = call(HttpMethod.GET, "/api/v1/projects", owner.token(), null).getBody().path("data");
        JsonNode otherList = call(HttpMethod.GET, "/api/v1/projects", other.token(), null).getBody().path("data");

        assertTrue(containsProject(ownerList, project.path("id").asText()));
        assertFalse(containsProject(otherList, project.path("id").asText()), "非成员看不到他人项目");
    }

    @Test
    void rejectsInvalidPayload() {
        Account account = account("invalid");

        ResponseEntity<JsonNode> badDates = call(HttpMethod.POST, "/api/v1/projects", account.token(),
                projectBody("日期颠倒", List.of("aliyun"), "2026-06-30", "2026-01-01"));
        ResponseEntity<JsonNode> badCloud = call(HttpMethod.POST, "/api/v1/projects", account.token(),
                projectBody("未知云", List.of("aws"), "2026-01-01", "2026-06-30"));
        ResponseEntity<JsonNode> noClouds = call(HttpMethod.POST, "/api/v1/projects", account.token(),
                projectBody("无云", List.of(), "2026-01-01", "2026-06-30"));

        assertEquals(40001, badDates.getBody().path("code").asInt());
        assertEquals(40001, badCloud.getBody().path("code").asInt());
        assertEquals(40001, noClouds.getBody().path("code").asInt());
    }

    @Test
    void detailRequiresMembership() {
        Account owner = account("detail-owner");
        Account outsider = account("detail-outsider");
        String projectId = createProject(owner, "详情项目").path("id").asText();

        ResponseEntity<JsonNode> denied = call(HttpMethod.GET, "/api/v1/projects/" + projectId, outsider.token(), null);
        ResponseEntity<JsonNode> allowed = call(HttpMethod.GET, "/api/v1/projects/" + projectId, owner.token(), null);

        assertEquals(40301, denied.getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, allowed.getStatusCode());
        assertEquals("详情项目", allowed.getBody().path("data").path("name").asText());
    }

    @Test
    void onlyProjectManagerCanEdit() {
        Account manager = account("edit-pm");
        String projectId = createProject(manager, "编辑项目").path("id").asText();
        Account engineer = account("edit-engineer");
        TenantContext.runAs(engineer.tenantId().toString(), null, () -> jdbc.update(
                "insert into member (project_id, tenant_id, user_id, roles) values (?, ?, ?, '{ENGINEER}')",
                UUID.fromString(projectId), engineer.tenantId(), engineer.userId()));

        ResponseEntity<JsonNode> denied = call(HttpMethod.PUT, "/api/v1/projects/" + projectId, engineer.token(),
                projectBody("工程师改名", List.of("aliyun"), "2026-01-01", "2026-06-30"));
        ResponseEntity<JsonNode> allowed = call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(),
                projectBody("新名称", List.of("tencent"), "2026-02-01", "2026-08-31"));

        assertEquals(40301, denied.getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, allowed.getStatusCode(), String.valueOf(allowed.getBody()));
        assertEquals("新名称", allowed.getBody().path("data").path("name").asText());
        assertEquals(List.of("tencent"), toList(allowed.getBody().path("data").path("clouds")));
    }

    @Test
    void archivedProjectRejectsWritesUntilUnarchived() {
        Account manager = account("archive");
        String projectId = createProject(manager, "归档项目").path("id").asText();

        ResponseEntity<JsonNode> archived = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null);
        assertEquals(HttpStatus.OK, archived.getStatusCode(), String.valueOf(archived.getBody()));
        assertEquals("archived", archived.getBody().path("data").path("status").asText());
        assertFalse(archived.getBody().path("data").path("archivedAt").asText().isEmpty());

        ResponseEntity<JsonNode> edit = call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(),
                projectBody("归档后改名", List.of("aliyun"), "2026-01-01", "2026-06-30"));
        ResponseEntity<JsonNode> archiveAgain = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null);
        ResponseEntity<JsonNode> read = call(HttpMethod.GET, "/api/v1/projects/" + projectId, manager.token(), null);

        assertEquals(40302, edit.getBody().path("code").asInt(), "归档后写接口返回项目已归档");
        assertEquals(40302, archiveAgain.getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, read.getStatusCode(), "归档后读接口仍可用");

        ResponseEntity<JsonNode> unarchived = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/unarchive",
                manager.token(), null);
        assertEquals(HttpStatus.OK, unarchived.getStatusCode(), String.valueOf(unarchived.getBody()));
        assertEquals("active", unarchived.getBody().path("data").path("status").asText());

        ResponseEntity<JsonNode> editAfter = call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(),
                projectBody("恢复后改名", List.of("aliyun"), "2026-01-01", "2026-06-30"));
        assertEquals(HttpStatus.OK, editAfter.getStatusCode(), String.valueOf(editAfter.getBody()));
    }

    @Test
    void unarchiveRequiresProjectManager() {
        Account manager = account("unarchive-pm");
        String projectId = createProject(manager, "取消归档项目").path("id").asText();
        Account engineer = account("unarchive-engineer");
        TenantContext.runAs(engineer.tenantId().toString(), null, () -> jdbc.update(
                "insert into member (project_id, tenant_id, user_id, roles) values (?, ?, ?, '{ENGINEER}')",
                UUID.fromString(projectId), engineer.tenantId(), engineer.userId()));
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive", manager.token(), null);

        ResponseEntity<JsonNode> denied = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/unarchive",
                engineer.token(), null);

        assertEquals(40301, denied.getBody().path("code").asInt());
    }

    @Test
    void archivingStopsActiveCollectTasks() {
        Account manager = account("stop-tasks");
        String projectId = createProject(manager, "停止任务项目").path("id").asText();
        UUID pending = UUID.randomUUID();
        UUID running = UUID.randomUUID();
        UUID completed = UUID.randomUUID();
        UUID failed = UUID.randomUUID();
        UUID cancelled = UUID.randomUUID();
        UUID stopped = UUID.randomUUID();
        insertTask(pending, manager, projectId, "pending");
        insertTask(running, manager, projectId, "running");
        insertTask(completed, manager, projectId, "completed");
        insertTask(failed, manager, projectId, "failed");
        insertTask(cancelled, manager, projectId, "cancelled");
        insertTask(stopped, manager, projectId, "stopped");

        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive", manager.token(), null);

        assertEquals("stopped", taskStatus(manager.tenantId(), pending), "未开始的 pending 置为 stopped");
        assertEquals("stopped", taskStatus(manager.tenantId(), running), "运行中的 running 置为 stopped");
        assertEquals("completed", taskStatus(manager.tenantId(), completed), "已结束的 completed 不改动");
        assertEquals("failed", taskStatus(manager.tenantId(), failed), "已结束的 failed 不改动");
        assertEquals("cancelled", taskStatus(manager.tenantId(), cancelled), "已结束的 cancelled 不改动");
        assertEquals("stopped", taskStatus(manager.tenantId(), stopped), "已停止的任务不改动");
    }

    @Test
    void projectOfAnotherTenantIsInvisible() {
        Account owner = account("tenant-owner");
        Account other = account("tenant-other");
        String projectId = createProject(owner, "跨租户项目").path("id").asText();

        ResponseEntity<JsonNode> detail = call(HttpMethod.GET, "/api/v1/projects/" + projectId, other.token(), null);
        JsonNode list = call(HttpMethod.GET, "/api/v1/projects", other.token(), null).getBody().path("data");

        assertEquals(40301, detail.getBody().path("code").asInt());
        assertFalse(containsProject(list, projectId));
    }

    private void insertTask(UUID taskId, Account account, String projectId, String status) {
        TenantContext.runAs(account.tenantId().toString(), null, () -> jdbc.update(
                "insert into collect_task (id, tenant_id, project_id, name, method, targets, status, created_by)"
                        + " values (?, ?, ?, ?, 'ssh', '[]'::jsonb, ?, ?)",
                taskId, account.tenantId(), UUID.fromString(projectId), "任务-" + status, status, account.userId()));
    }

    private String taskStatus(UUID tenantId, UUID taskId) {
        return TenantContext.callAs(tenantId.toString(), null, () -> jdbc.queryForObject(
                "select status from collect_task where id = ?", String.class, taskId));
    }

    private static boolean containsProject(JsonNode list, String projectId) {
        for (JsonNode item : list) {
            if (projectId.equals(item.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> toList(JsonNode array) {
        List<String> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
