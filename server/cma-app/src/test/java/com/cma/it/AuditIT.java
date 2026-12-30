package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.platform.audit.AuditPartitionMaintainer;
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

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-06 审计（需求 D-11、PRD 第 4 章）：
 * 登录与项目成员操作写入审计、按项目分页查询与过滤、导出 CSV 并记录导出本身、
 * 跨租户与跨项目不可见、仅工作台角色可查、按月分区可写。
 */
class AuditIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String LOGS = "/api/v1/projects/%s/audit-logs";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Autowired
    private AuditPartitionMaintainer partitionMaintainer;

    private record Account(UUID tenantId, UUID userId, String email, String token) {}

    /** 新建租户及其首个账号（项目经理） */
    private Account account(String label) {
        UUID tenantId = UUID.randomUUID();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        return user(tenantId, label);
    }

    /** 在指定租户内新建账号（成员必须与项目同租户） */
    private Account user(UUID tenantId, String label) {
        UUID userId = UUID.randomUUID();
        String email = label + "-" + UUID.randomUUID() + "@example.com";
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户-" + label, passwordVerifier.encode(PASSWORD));
        return new Account(tenantId, userId, email, login(email, PASSWORD));
    }

    private ResponseEntity<JsonNode> post(String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String login(String email, String password) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", password);
        ResponseEntity<JsonNode> res = post("/api/v1/auth/login", body);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("accessToken").asText();
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<String> download(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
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

    private static Map<String, Object> editBody(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("customer", "客户");
        body.put("clouds", List.of("aliyun"));
        body.put("startDate", "2026-01-01");
        body.put("endDate", "2026-06-30");
        return body;
    }

    private JsonNode logs(String projectId, String token, String query) {
        ResponseEntity<JsonNode> res = call(HttpMethod.GET, LOGS.formatted(projectId) + query, token, null);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data");
    }

    private static List<String> actions(JsonNode page) {
        List<String> actions = new ArrayList<>();
        page.path("items").forEach(item -> actions.add(item.path("action").asText()));
        return actions;
    }

    private int countRows(String tenantId, String action) {
        Integer count = jdbc.queryForObject(
                "select count(*) from audit_log where tenant_id = ?::uuid and action = ?", Integer.class,
                tenantId, action);
        return count == null ? 0 : count;
    }

    private int countDetail(String tenantId, String action, String key, String value) {
        Integer count = jdbc.queryForObject(
                "select count(*) from audit_log where tenant_id = ?::uuid and action = ? and detail ->> ? = ?",
                Integer.class, tenantId, action, key, value);
        return count == null ? 0 : count;
    }

    @Test
    void recordsLoginSuccessAndFailure() {
        Account account = account("login");

        // 登录成功
        assertEquals(1, countRows(account.tenantId().toString(), "LOGIN_SUCCESS"));
        Map<String, Object> row = jdbc.queryForMap(
                "select actor, target, detail ->> 'result' as result, project_id from audit_log"
                        + " where tenant_id = ?::uuid and action = 'LOGIN_SUCCESS'", account.tenantId().toString());
        assertEquals(account.userId().toString(), row.get("actor"));
        assertEquals(account.email(), row.get("target"));
        assertEquals("ok", row.get("result"));
        assertNull(row.get("project_id"), "登录与具体项目无关");

        // 密码错误
        Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("email", account.email());
        wrong.put("password", "wrong-password");
        assertEquals(40101, post("/api/v1/auth/login", wrong).getBody().path("code").asInt());
        assertEquals(1, countRows(account.tenantId().toString(), "LOGIN_FAILED"));
        assertEquals(1, countDetail(account.tenantId().toString(), "LOGIN_FAILED", "result", "bad-credentials"));

        // 账号不存在不写审计（避免暴露账号是否存在）
        Map<String, Object> unknown = new LinkedHashMap<>();
        unknown.put("email", "nobody-" + UUID.randomUUID() + "@example.com");
        unknown.put("password", PASSWORD);
        assertEquals(40101, post("/api/v1/auth/login", unknown).getBody().path("code").asInt());
        assertEquals(1, countRows(account.tenantId().toString(), "LOGIN_FAILED"));
    }

    @Test
    void recordsLockedLoginAfterRepeatedFailures() {
        Account account = account("locked");
        Map<String, Object> wrong = new LinkedHashMap<>();
        wrong.put("email", account.email());
        wrong.put("password", "wrong-password");
        for (int i = 0; i < 4; i++) {
            assertEquals(40101, post("/api/v1/auth/login", wrong).getBody().path("code").asInt());
        }

        ResponseEntity<JsonNode> locked = post("/api/v1/auth/login", wrong);

        assertEquals(40102, locked.getBody().path("code").asInt(), "第 5 次失败后锁定");
        assertEquals(5, countRows(account.tenantId().toString(), "LOGIN_FAILED"));
        assertEquals(1, countDetail(account.tenantId().toString(), "LOGIN_FAILED", "result", "locked"),
                "触发锁定的那次记为 locked");
        assertEquals(4, countDetail(account.tenantId().toString(), "LOGIN_FAILED", "result", "bad-credentials"));
    }

    @Test
    void recordsProjectAndMemberOperations() {
        Account manager = account("ops");
        String projectId = createProject(manager, "审计项目");
        Account engineer = user(manager.tenantId(), "ops-engineer");
        String members = "/api/v1/projects/" + projectId + "/members";

        call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(), editBody("审计项目-改名"));
        call(HttpMethod.POST, members, manager.token(), Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        call(HttpMethod.PUT, members + "/" + engineer.userId(), manager.token(), Map.of("roles", List.of("ARCHITECT")));
        call(HttpMethod.DELETE, members + "/" + engineer.userId(), manager.token(), null);
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive", manager.token(), null);
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/unarchive", manager.token(), null);

        List<String> actions = actions(logs(projectId, manager.token(), "?size=100"));

        JsonNode changed = logs(projectId, manager.token(), "?action=MEMBER_ROLE_CHANGE")
                .path("items").get(0).path("detail");
        assertEquals("ENGINEER", changed.path("from").get(0).asText());
        assertEquals("ARCHITECT", changed.path("to").get(0).asText());
        assertTrue(actions.containsAll(List.of("PROJECT_CREATE", "PROJECT_UPDATE", "MEMBER_INVITE",
                "MEMBER_ROLE_CHANGE", "MEMBER_REMOVE", "PROJECT_ARCHIVE", "PROJECT_UNARCHIVE")), actions.toString());
        assertEquals(projectId, logs(projectId, manager.token(), "?action=PROJECT_CREATE").path("items").get(0)
                .path("projectId").asText());
        assertEquals("审计项目-改名", logs(projectId, manager.token(), "?action=PROJECT_UPDATE")
                .path("items").get(0).path("target").asText());
    }

    @Test
    void recordsInvitationAcceptance() {
        Account manager = account("invite-audit");
        String projectId = createProject(manager, "邀请审计项目");
        String customerEmail = "customer-" + UUID.randomUUID() + "@example.com";

        ResponseEntity<JsonNode> invited = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members",
                manager.token(), Map.of("email", customerEmail, "roles", List.of("CUSTOMER")));
        String token = invited.getBody().path("data").path("inviteUrl").asText();
        token = token.substring(token.lastIndexOf('/') + 1);
        post("/api/v1/auth/invitations/" + token + "/accept", Map.of("password", "new-customer-password"));

        JsonNode accepted = logs(projectId, manager.token(), "?action=INVITATION_ACCEPTED").path("items").get(0);

        assertEquals(customerEmail, accepted.path("target").asText());
        assertEquals("CUSTOMER", accepted.path("detail").path("role").asText());
    }

    @Test
    void pagesAndFiltersByActionAndTime() {
        Account manager = account("query");
        String projectId = createProject(manager, "查询项目");
        for (int i = 1; i <= 3; i++) {
            call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(), editBody("查询项目-" + i));
        }

        JsonNode all = logs(projectId, manager.token(), "");
        assertEquals(4, all.path("total").asInt(), "创建 1 条 + 编辑 3 条");
        assertEquals(1, all.path("page").asInt());
        assertEquals(20, all.path("size").asInt());
        assertEquals(4, all.path("items").size());

        JsonNode firstPage = logs(projectId, manager.token(), "?page=1&size=2");
        JsonNode secondPage = logs(projectId, manager.token(), "?page=2&size=2");
        assertEquals(2, firstPage.path("items").size());
        assertEquals(2, secondPage.path("items").size());
        assertEquals(4, secondPage.path("total").asInt());
        assertNotEquals(firstPage.path("items").get(0).path("id").asText(),
                secondPage.path("items").get(0).path("id").asText());
        assertTrue(firstPage.path("items").get(0).path("createdAt").asText()
                        .compareTo(firstPage.path("items").get(1).path("createdAt").asText()) >= 0,
                "按时间倒序");

        assertEquals(3, logs(projectId, manager.token(), "?action=PROJECT_UPDATE").path("total").asInt());
        assertEquals(1, logs(projectId, manager.token(), "?action=PROJECT_CREATE").path("total").asInt());
        assertEquals(0, logs(projectId, manager.token(), "?action=MEMBER_INVITE").path("total").asInt());

        assertEquals(4, logs(projectId, manager.token(),
                "?from=2020-01-01T00:00:00Z&to=2100-01-01T00:00:00Z").path("total").asInt());
        assertEquals(0, logs(projectId, manager.token(), "?from=2100-01-01T00:00:00Z").path("total").asInt());
        assertEquals(0, logs(projectId, manager.token(), "?to=2020-01-01T00:00:00Z").path("total").asInt());
    }

    @Test
    void rejectsInvalidQueryParameters() {
        Account manager = account("invalid");
        String projectId = createProject(manager, "参数项目");

        assertEquals(40001, call(HttpMethod.GET, LOGS.formatted(projectId) + "?size=101", manager.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.GET, LOGS.formatted(projectId) + "?from=not-a-time", manager.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40101, call(HttpMethod.GET, LOGS.formatted(projectId), "not-a-token", null)
                .getBody().path("code").asInt());
    }

    @Test
    void exportsCsvAndRecordsTheExport() {
        Account manager = account("export");
        String projectId = createProject(manager, "导出项目");
        call(HttpMethod.PUT, "/api/v1/projects/" + projectId, manager.token(), editBody("导出项目,含逗号"));

        ResponseEntity<String> res = download(LOGS.formatted(projectId) + "/export", manager.token());

        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertTrue(res.getHeaders().getFirst("Content-Disposition").contains("audit-logs.csv"));
        String csv = res.getBody();
        assertTrue(csv.startsWith("\uFEFF时间,操作人,动作,对象,详情\n"), csv);
        assertTrue(csv.contains("创建项目,导出项目,"), csv);
        assertTrue(csv.contains("修改项目,\"导出项目,含逗号\""), "含逗号的字段加引号");
        assertTrue(csv.contains("用户-export,创建项目"), csv);
        assertFalse(csv.contains(manager.userId().toString()), "CSV 操作人不得展示账号标识");
        assertEquals(2, csv.split("\n").length - 1, "表头之外两条记录");

        JsonNode created = logs(projectId, manager.token(), "?action=PROJECT_CREATE");
        assertEquals("用户-export", created.path("items").get(0).path("actorLabel").asText());
        assertEquals("创建项目", created.path("items").get(0).path("actionLabel").asText());
        assertEquals("导出项目", created.path("items").get(0).path("targetLabel").asText());
        assertEquals("客户：客户；目标云：阿里云", created.path("items").get(0).path("detailSummary").asText());

        JsonNode exported = logs(projectId, manager.token(), "?action=EXPORT");
        assertEquals(1, exported.path("total").asInt(), "导出动作本身写入审计");
        assertEquals("audit-logs", exported.path("items").get(0).path("target").asText());
        assertEquals("审计日志", exported.path("items").get(0).path("targetLabel").asText());
    }

    @Test
    void filtersByProjectWithinSameTenant() {
        Account manager = account("scope");
        String first = createProject(manager, "范围项目一");
        String second = createProject(manager, "范围项目二");
        call(HttpMethod.PUT, "/api/v1/projects/" + second, manager.token(), editBody("范围项目二-改名"));

        assertEquals(1, logs(first, manager.token(), "").path("total").asInt(), "项目一只有创建记录");
        assertEquals(2, logs(second, manager.token(), "").path("total").asInt());
        assertEquals("范围项目一", logs(first, manager.token(), "").path("items").get(0).path("target").asText());
    }

    @Test
    void hidesLogsFromOtherTenantsAndNonMembers() {
        Account owner = account("owner");
        String projectId = createProject(owner, "隔离项目");
        Account otherTenant = account("other-tenant");
        Account sameTenantOutsider = user(owner.tenantId(), "outsider");
        Account engineer = user(owner.tenantId(), "member-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", owner.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));

        assertEquals(40301, call(HttpMethod.GET, LOGS.formatted(projectId), otherTenant.token(), null)
                .getBody().path("code").asInt(), "其他租户不可见");
        assertEquals(40301, call(HttpMethod.GET, LOGS.formatted(projectId), sameTenantOutsider.token(), null)
                .getBody().path("code").asInt(), "同租户非成员不可见");
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, LOGS.formatted(projectId), engineer.token(), null)
                .getStatusCode(), "项目工程师可查");
        assertFalse(download(LOGS.formatted(projectId) + "/export", otherTenant.token()).getBody()
                .contains("隔离项目"), "导出同样受项目权限约束");
    }

    @Test
    void requiresWorkbenchPermission() {
        Account manager = account("perm");
        String projectId = createProject(manager, "权限项目");
        String customerEmail = "customer-" + UUID.randomUUID() + "@example.com";
        ResponseEntity<JsonNode> invited = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members",
                manager.token(), Map.of("email", customerEmail, "roles", List.of("CUSTOMER")));
        String inviteUrl = invited.getBody().path("data").path("inviteUrl").asText();
        String token = inviteUrl.substring(inviteUrl.lastIndexOf('/') + 1);

        ResponseEntity<JsonNode> accepted = post("/api/v1/auth/invitations/" + token + "/accept",
                Map.of("password", "new-customer-password"));
        String customerToken = accepted.getBody().path("data").path("accessToken").asText();

        assertEquals(40301, call(HttpMethod.GET, LOGS.formatted(projectId), customerToken, null)
                .getBody().path("code").asInt(), "客户角色不可查看审计日志");
        assertEquals(40301, call(HttpMethod.GET, LOGS.formatted(projectId) + "/export", customerToken, null)
                .getBody().path("code").asInt(), "导出同样受权限约束");
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, LOGS.formatted(projectId), manager.token(), null)
                .getStatusCode());
    }

    @Test
    void partitionsCoverCurrentAndNextMonth() {
        Account manager = account("partition");
        String projectId = createProject(manager, "分区项目");

        partitionMaintainer.maintain();
        partitionMaintainer.maintain();

        YearMonth current = YearMonth.now(ZoneOffset.UTC);
        DateTimeFormatter suffix = DateTimeFormatter.ofPattern("yyyyMM");
        List<String> partitions = jdbc.queryForList("""
                select c.relname
                from pg_class c
                join pg_inherits i on i.inhrelid = c.oid
                join pg_class p on p.oid = i.inhparent
                where p.relname = 'audit_log'
                """, String.class);
        assertTrue(partitions.contains("audit_log_" + current.format(suffix)), partitions.toString());
        assertTrue(partitions.contains("audit_log_" + current.plusMonths(1).format(suffix)), partitions.toString());
        assertEquals(1, logs(projectId, manager.token(), "").path("total").asInt(), "重复维护后写入仍正常");
    }
}
