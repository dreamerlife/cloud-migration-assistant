package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-05 成员（需求 PJ-03）：
 * 按账号邀请、按邮箱邀请客户（首次登录设置密码）、修改角色、移除成员、接受邀请后只能看到被邀请的项目。
 */
class MemberIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;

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

    private String login(String email, String password) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", password);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("accessToken").asText();
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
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

    private static Map<String, Object> inviteBody(String email, String role) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("roles", List.of(role));
        return body;
    }

    private String membersPath(String projectId) {
        return "/api/v1/projects/" + projectId + "/members";
    }

    @Test
    void invitesExistingAccountDirectly() {
        Account manager = account("invite-account");
        String projectId = createProject(manager, "账号邀请项目");
        Account engineer = user(manager.tenantId(), "invite-engineer");

        ResponseEntity<JsonNode> res = call(HttpMethod.POST, membersPath(projectId), manager.token(),
                inviteBody(engineer.email(), "ENGINEER"));

        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        assertEquals("ENGINEER", res.getBody().path("data").path("member").path("roles").get(0).asText());
        assertTrue(res.getBody().path("data").path("member").path("activated").asBoolean());
        assertTrue(res.getBody().path("data").path("inviteUrl").isNull(), "账号邀请不返回设置密码链接");

        JsonNode list = call(HttpMethod.GET, membersPath(projectId), manager.token(), null).getBody().path("data");
        assertEquals(2, list.size());
    }

    @Test
    void invitesCustomerByEmailAndAcceptsInvitation() {
        Account manager = account("invite-customer");
        String projectId = createProject(manager, "客户邀请项目");
        String otherProjectId = createProject(manager, "其他项目");
        String customerEmail = "customer-" + UUID.randomUUID() + "@example.com";

        ResponseEntity<JsonNode> invited = call(HttpMethod.POST, membersPath(projectId), manager.token(),
                inviteBody(customerEmail, "CUSTOMER"));
        assertEquals(HttpStatus.OK, invited.getStatusCode(), String.valueOf(invited.getBody()));
        String inviteUrl = invited.getBody().path("data").path("inviteUrl").asText();
        assertFalse(inviteUrl.isEmpty(), "新建客户账号返回设置密码链接");
        assertFalse(invited.getBody().path("data").path("member").path("activated").asBoolean());
        String token = inviteUrl.substring(inviteUrl.lastIndexOf('/') + 1);

        Map<String, Object> acceptBody = new LinkedHashMap<>();
        acceptBody.put("password", "new-customer-password");
        ResponseEntity<JsonNode> accepted = rest.exchange("/api/v1/auth/invitations/" + token + "/accept",
                HttpMethod.POST, new HttpEntity<>(acceptBody, jsonHeaders()), JsonNode.class);
        assertEquals(HttpStatus.OK, accepted.getStatusCode(), String.valueOf(accepted.getBody()));
        String customerToken = accepted.getBody().path("data").path("accessToken").asText();

        JsonNode projects = call(HttpMethod.GET, "/api/v1/projects", customerToken, null).getBody().path("data");
        assertEquals(1, projects.size(), "客户只能看到被邀请的项目");
        assertEquals(projectId, projects.get(0).path("id").asText());
        assertEquals("CUSTOMER", projects.get(0).path("roles").get(0).asText());

        ResponseEntity<JsonNode> other = call(HttpMethod.GET, "/api/v1/projects/" + otherProjectId, customerToken,
                null);
        assertEquals(40301, other.getBody().path("code").asInt(), "未被邀请的项目不可访问");

        ResponseEntity<JsonNode> reuse = rest.exchange("/api/v1/auth/invitations/" + token + "/accept",
                HttpMethod.POST, new HttpEntity<>(acceptBody, jsonHeaders()), JsonNode.class);
        assertEquals(40001, reuse.getBody().path("code").asInt(), "邀请链接一次性有效");
    }

    @Test
    void rejectsInvalidInvitationTokenAndShortPassword() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("password", "short");
        ResponseEntity<JsonNode> shortPassword = rest.exchange("/api/v1/auth/invitations/whatever/accept",
                HttpMethod.POST, new HttpEntity<>(body, jsonHeaders()), JsonNode.class);
        assertEquals(40001, shortPassword.getBody().path("code").asInt());

        body.put("password", "long-enough-password");
        ResponseEntity<JsonNode> unknownToken = rest.exchange("/api/v1/auth/invitations/whatever/accept",
                HttpMethod.POST, new HttpEntity<>(body, jsonHeaders()), JsonNode.class);
        assertEquals(40001, unknownToken.getBody().path("code").asInt());
    }

    @Test
    void rejectsInvitingExistingMemberAndServiceRoleByEmail() {
        Account manager = account("invite-dup");
        String projectId = createProject(manager, "重复邀请项目");

        ResponseEntity<JsonNode> duplicate = call(HttpMethod.POST, membersPath(projectId), manager.token(),
                inviteBody(manager.email(), "ARCHITECT"));
        ResponseEntity<JsonNode> serviceRole = call(HttpMethod.POST, membersPath(projectId), manager.token(),
                inviteBody("new-" + UUID.randomUUID() + "@example.com", "ENGINEER"));

        assertEquals(40901, duplicate.getBody().path("code").asInt());
        assertEquals(40001, serviceRole.getBody().path("code").asInt(), "按邮箱邀请仅用于客户方成员");
    }

    @Test
    void onlyProjectManagerManagesMembers() {
        Account manager = account("manage-pm");
        String projectId = createProject(manager, "成员管理项目");
        Account engineer = user(manager.tenantId(), "manage-engineer");
        call(HttpMethod.POST, membersPath(projectId), manager.token(), inviteBody(engineer.email(), "ENGINEER"));

        ResponseEntity<JsonNode> list = call(HttpMethod.GET, membersPath(projectId), engineer.token(), null);
        ResponseEntity<JsonNode> change = call(HttpMethod.PUT,
                membersPath(projectId) + "/" + engineer.userId(), engineer.token(),
                Map.of("roles", List.of("ARCHITECT")));
        ResponseEntity<JsonNode> remove = call(HttpMethod.DELETE,
                membersPath(projectId) + "/" + engineer.userId(), engineer.token(), null);

        assertEquals(40301, list.getBody().path("code").asInt());
        assertEquals(40301, change.getBody().path("code").asInt());
        assertEquals(40301, remove.getBody().path("code").asInt());
    }

    @Test
    void changesRoleAndKeepsAtLeastOneProjectManager() {
        Account manager = account("role-pm");
        String projectId = createProject(manager, "角色项目");
        Account engineer = user(manager.tenantId(), "role-engineer");
        call(HttpMethod.POST, membersPath(projectId), manager.token(), inviteBody(engineer.email(), "ENGINEER"));

        ResponseEntity<JsonNode> changed = call(HttpMethod.PUT, membersPath(projectId) + "/" + engineer.userId(),
                manager.token(), Map.of("roles", List.of("ARCHITECT")));
        ResponseEntity<JsonNode> demoteLastPm = call(HttpMethod.PUT, membersPath(projectId) + "/" + manager.userId(),
                manager.token(), Map.of("roles", List.of("ENGINEER")));

        assertEquals(HttpStatus.OK, changed.getStatusCode(), String.valueOf(changed.getBody()));
        assertEquals("ARCHITECT", changed.getBody().path("data").path("roles").get(0).asText());
        assertEquals(40901, demoteLastPm.getBody().path("code").asInt(), "项目至少保留一名项目经理");
    }

    @Test
    void removesMemberAndRevokesAccess() {
        Account manager = account("remove-pm");
        String projectId = createProject(manager, "移除成员项目");
        Account engineer = user(manager.tenantId(), "remove-engineer");
        call(HttpMethod.POST, membersPath(projectId), manager.token(), inviteBody(engineer.email(), "ENGINEER"));

        ResponseEntity<JsonNode> removeLastPm = call(HttpMethod.DELETE,
                membersPath(projectId) + "/" + manager.userId(), manager.token(), null);
        ResponseEntity<JsonNode> removed = call(HttpMethod.DELETE,
                membersPath(projectId) + "/" + engineer.userId(), manager.token(), null);
        ResponseEntity<JsonNode> afterRemoval = call(HttpMethod.GET, "/api/v1/projects/" + projectId,
                engineer.token(), null);

        assertEquals(40901, removeLastPm.getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, removed.getStatusCode());
        assertNull(removed.getBody().path("data").isNull() ? null : "data");
        assertEquals(40301, afterRemoval.getBody().path("code").asInt(), "移除后不再有项目权限");
    }

    @Test
    void archivedProjectRejectsMemberWrites() {
        Account manager = account("archived-members");
        String projectId = createProject(manager, "归档成员项目");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive", manager.token(), null);

        ResponseEntity<JsonNode> invite = call(HttpMethod.POST, membersPath(projectId), manager.token(),
                inviteBody("late-" + UUID.randomUUID() + "@example.com", "CUSTOMER"));
        ResponseEntity<JsonNode> list = call(HttpMethod.GET, membersPath(projectId), manager.token(), null);

        assertEquals(40302, invite.getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, list.getStatusCode(), "归档后仍可查看成员");
        assertNotNull(list.getBody().path("data"));
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    @Test
    void combinedRolesAreCanonicalAndRejectInvalidReplacements() {
        Account manager = account("combined");
        String project = createProject(manager, "多角色测试");
        Account staff = user(manager.tenantId(), "staff");
        String path = membersPath(project);
        List<String> expected = List.of("ENGINEER", "ARCHITECT", "PM");
        JsonNode result = call(HttpMethod.POST, path, manager.token(), Map.of("email", staff.email(),
                "roles", List.of("PM", "ENGINEER", "ARCHITECT"))).getBody();
        assertEquals(0, result.path("code").asInt(), result::toString);
        JsonNode member = result.path("data").path("member");
        assertFalse(member.has("role"));
        assertEquals(expected, java.util.stream.StreamSupport.stream(member.path("roles").spliterator(), false)
                        .map(JsonNode::asText).toList());
        String update = path + "/" + staff.userId();
        for (Object roles : List.of(List.of(), List.of("CUSTOMER", "PM"), List.of("ENGINEER", "ENGINEER"),
                List.of("UNKNOWN"), List.of("PLATFORM_ADMIN"), "PM")) {
            assertEquals(40001, call(HttpMethod.PUT, update, manager.token(), Map.of("roles", roles))
                    .getBody().path("code").asInt(), roles::toString);
        }
        assertEquals(40001, call(HttpMethod.PUT, update, manager.token(), Map.of("role", "PM"))
                .getBody().path("code").asInt());
        assertEquals(0, call(HttpMethod.PUT, update, manager.token(), Map.of("roles", List.of("ENGINEER", "PM")))
                .getBody().path("code").asInt());
        assertEquals(0, call(HttpMethod.PUT, path + "/" + manager.userId(), manager.token(),
                Map.of("roles", List.of("ARCHITECT"))).getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, path, manager.token(), null).getBody().path("code").asInt());
        assertEquals(40901, call(HttpMethod.PUT, update, staff.token(), Map.of("roles", List.of("ENGINEER")))
                .getBody().path("code").asInt());
        assertEquals(40901, call(HttpMethod.DELETE, update, staff.token(), null).getBody().path("code").asInt());
        assertEquals(200, call(HttpMethod.GET, path, staff.token(), null).getStatusCode().value());
    }

    @Test
    void twoManagersCannotConcurrentlyRemoveTheirLastManagerRole() throws Exception {
        Account first = account("pm-race");
        String project = createProject(first, "并发变更");
        Account second = user(first.tenantId(), "second");
        String path = membersPath(project);
        assertEquals(0, call(HttpMethod.POST, path, first.token(), Map.of("email", second.email(),
                "roles", List.of("ENGINEER", "PM"))).getBody().path("code").asInt());
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures = List.of(first, second).stream().map(actor -> pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return call(HttpMethod.PUT, path + "/" + actor.userId(), actor.token(),
                        Map.of("roles", List.of("ARCHITECT"))).getBody().path("code").asInt();
            })).toList();
            assertEquals(List.of(0, 40901), List.of(futures.get(0).get(15, java.util.concurrent.TimeUnit.SECONDS),
                    futures.get(1).get(15, java.util.concurrent.TimeUnit.SECONDS)).stream().sorted().toList());
        }
    }
}
