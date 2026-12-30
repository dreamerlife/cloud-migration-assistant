package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.Permission;
import com.cma.common.Role;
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

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-03 权限（需求 PJ-04）：按 PRD 2.1 权限表生成"4 角色 × 全部权限码"的权限测试。
 * 期望值直接取自 PRD 2.1，并同时校验 cma-common 的 Permission 与之一致。
 */
class PermissionIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    /** PRD 2.1 角色权限表 */
    private static final Map<Permission, Set<Role>> PRD_MATRIX = new EnumMap<>(Map.of(
            Permission.TASK, Set.of(Role.ENGINEER),
            Permission.MIGRATION, Set.of(Role.ENGINEER),
            Permission.VIEW, Set.of(Role.ENGINEER, Role.ARCHITECT, Role.PM, Role.CUSTOMER),
            Permission.ADJUST, Set.of(Role.ARCHITECT),
            Permission.FREEZE, Set.of(Role.ARCHITECT, Role.PM),
            Permission.SURVEY, Set.of(Role.ENGINEER, Role.ARCHITECT, Role.PM, Role.CUSTOMER),
            Permission.MEMBER, Set.of(Role.PM),
            Permission.WORKBENCH, Set.of(Role.ENGINEER, Role.ARCHITECT, Role.PM)));

    private static final Map<Permission, String> PATHS = new EnumMap<>(Map.of(
            Permission.TASK, "task",
            Permission.MIGRATION, "migration",
            Permission.VIEW, "view",
            Permission.ADJUST, "adjust",
            Permission.FREEZE, "freeze",
            Permission.SURVEY, "survey",
            Permission.MEMBER, "member",
            Permission.WORKBENCH, "workbench"));

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;

    private record Fixture(UUID tenantId, UUID projectId, Map<Role, String> tokens, String outsiderToken) {}

    private Fixture seed() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "权限测试租户");
        Map<Role, String> tokens = new EnumMap<>(Role.class);
        TenantContext.runAs(tenantId.toString(), null, () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date)"
                            + " values (?, ?, ?, ?, '{aliyun}'::varchar(16)[], current_date, current_date + 30)",
                    projectId, tenantId, "权限测试项目", "客户");
            for (Role role : Role.values()) {
                tokens.put(role, createUser(tenantId, projectId, List.of(role.name())));
            }
        });
        String outsider = createUser(tenantId, null, null);
        return new Fixture(tenantId, projectId, tokens, outsider);
    }

    private String createUser(UUID tenantId, UUID projectId, List<String> roles) {
        UUID userId = UUID.randomUUID();
        String email = "perm-" + UUID.randomUUID() + "@example.com";
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户", passwordVerifier.encode(PASSWORD));
        if (projectId != null) {
            jdbc.update("insert into member (project_id, tenant_id, user_id, roles) values (?, ?, ?, ?::varchar[])",
                    projectId, tenantId, userId, "{" + String.join(",", roles) + "}");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", PASSWORD);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("accessToken").asText();
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    @Test
    void permissionEnumMatchesPrdTable() {
        for (Permission permission : Permission.values()) {
            Set<Role> expected = PRD_MATRIX.get(permission);
            assertTrue(expected != null, "PRD 2.1 未覆盖权限码 " + permission);
            for (Role role : Role.values()) {
                assertEquals(expected.contains(role), permission.allows(role),
                        permission + " 对角色 " + role + " 与 PRD 2.1 不一致");
            }
        }
    }

    @Test
    void everyRoleSeesExactlyThePermittedEndpoints() {
        Fixture fixture = seed();
        for (Role role : Role.values()) {
            for (Permission permission : Permission.values()) {
                String path = "/api/v1/projects/" + fixture.projectId() + "/_perm/" + PATHS.get(permission);
                ResponseEntity<JsonNode> res = get(path, fixture.tokens().get(role));
                boolean allowed = PRD_MATRIX.get(permission).contains(role);
                if (allowed) {
                    assertEquals(HttpStatus.OK, res.getStatusCode(),
                            role + " 应可访问 " + permission + "：" + res.getBody());
                    assertEquals(role.name(), res.getBody().path("data").asText(), "角色上下文应写入");
                } else {
                    assertEquals(HttpStatus.FORBIDDEN, res.getStatusCode(), role + " 不应访问 " + permission);
                    assertEquals(40301, res.getBody().path("code").asInt());
                }
            }
        }
    }

    @Test
    void nonMemberIsDeniedEverywhere() {
        Fixture fixture = seed();
        for (Permission permission : Permission.values()) {
            ResponseEntity<JsonNode> res = get(
                    "/api/v1/projects/" + fixture.projectId() + "/_perm/" + PATHS.get(permission),
                    fixture.outsiderToken());
            assertEquals(HttpStatus.FORBIDDEN, res.getStatusCode());
            assertEquals(40301, res.getBody().path("code").asInt());
        }
    }

    @Test
    void projectContextFromParameterOrHeader() {
        Fixture fixture = seed();
        String engineer = fixture.tokens().get(Role.ENGINEER);

        ResponseEntity<JsonNode> missing = get("/api/v1/_perm-noctx/task", engineer);
        assertEquals(40301, missing.getBody().path("code").asInt(), "缺少项目上下文应拒绝");

        ResponseEntity<JsonNode> byParam = get("/api/v1/_perm-noctx/task?projectId=" + fixture.projectId(), engineer);
        assertEquals(HttpStatus.OK, byParam.getStatusCode(), String.valueOf(byParam.getBody()));

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(engineer);
        headers.add("X-Project-Id", fixture.projectId().toString());
        ResponseEntity<JsonNode> byHeader = rest.exchange("/api/v1/_perm-noctx/task", HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
        assertEquals(HttpStatus.OK, byHeader.getStatusCode(), String.valueOf(byHeader.getBody()));

        ResponseEntity<JsonNode> malformed = get("/api/v1/_perm-noctx/task?projectId=not-a-uuid", engineer);
        assertEquals(40001, malformed.getBody().path("code").asInt());
    }

    @Test
    void unauthenticatedRequestIsRejected() {
        Fixture fixture = seed();
        ResponseEntity<JsonNode> res = rest.getForEntity(
                "/api/v1/projects/" + fixture.projectId() + "/_perm/task", JsonNode.class);

        assertEquals(HttpStatus.UNAUTHORIZED, res.getStatusCode());
        assertEquals(40101, res.getBody().path("code").asInt());
    }

    @Test
    void everyServiceCombinationUsesOnlyTheUnion() {
        Fixture fixture = seed();
        List<Role> service = List.of(Role.ENGINEER, Role.ARCHITECT, Role.PM);
        for (int mask = 1; mask < 8; mask++) {
            List<String> roles = new java.util.ArrayList<>();
            for (int i = 0; i < service.size(); i++) {
                if ((mask & (1 << i)) != 0) roles.add(service.get(i).name());
            }
            String token = TenantContext.callAs(fixture.tenantId().toString(), null,
                    () -> createUser(fixture.tenantId(), fixture.projectId(), roles));
            for (Permission permission : Permission.values()) {
                boolean allowed = PRD_MATRIX.get(permission).stream().anyMatch(role -> roles.contains(role.name()));
                var response = get("/api/v1/projects/" + fixture.projectId() + "/_perm/" + PATHS.get(permission), token);
                assertEquals(allowed ? 200 : 403, response.getStatusCode().value(), roles + " " + permission);
                if (allowed) assertEquals(String.join(",", roles), response.getBody().path("data").asText());
            }
        }
    }
}
