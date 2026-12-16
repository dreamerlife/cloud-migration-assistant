package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.platform.persistence.CmaTenantLineHandler;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-02 多租户隔离（需求 PJ-05，架构 5.4）：
 * 连接取出时设置 app.tenant_id、MyBatis-Plus 租户插件自动追加条件、行级安全对非属主角色生效、
 * 遍历全部 GET 接口读不到对方租户数据。
 */
class TenantIsolationIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String PROBE_ROLE = "cma_rls_probe";
    private static final String PROBE_PASSWORD = "probe";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ItProjectMapper projectMapper;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;

    private record Tenant(UUID tenantId, UUID userId, UUID projectId, String email, String projectName) {

        List<String> markers() {
            return List.of(tenantId.toString(), userId.toString(), projectId.toString(), email, projectName);
        }
    }

    private Tenant seed(String label) {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        String email = label + "-" + UUID.randomUUID() + "@example.com";
        String projectName = "项目-" + label + "-" + UUID.randomUUID();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户-" + label, passwordVerifier.encode(PASSWORD));
        jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date)"
                        + " values (?, ?, ?, ?, '{aliyun}'::varchar(16)[], current_date, current_date + 30)",
                projectId, tenantId, projectName, "客户-" + label);
        jdbc.update("insert into member (project_id, tenant_id, user_id, role) values (?, ?, ?, 'PM')",
                projectId, tenantId, userId);
        return new Tenant(tenantId, userId, projectId, email, projectName);
    }

    private String login(Tenant tenant) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", tenant.email());
        body.put("password", PASSWORD);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("accessToken").asText();
    }

    @Test
    void connectionCarriesTenantSessionParameter() {
        Tenant tenant = seed("session");
        try {
            TenantContext.set(tenant.tenantId().toString(), tenant.userId().toString());
            assertEquals(tenant.tenantId().toString(),
                    jdbc.queryForObject("select current_setting('app.tenant_id')", String.class));
        } finally {
            TenantContext.clear();
        }
        assertEquals(CmaTenantLineHandler.NO_TENANT,
                jdbc.queryForObject("select current_setting('app.tenant_id')", String.class),
                "无租户上下文时写入哨兵值，策略比较不成立");
    }

    @Test
    void mybatisPluginFiltersProjectsByTenant() {
        Tenant first = seed("plugin-a");
        Tenant second = seed("plugin-b");
        try {
            TenantContext.set(first.tenantId().toString(), first.userId().toString());
            List<ItProjectRow> firstRows = projectMapper.selectAll();
            assertTrue(firstRows.stream().anyMatch(row -> first.projectName().equals(row.getName())));
            assertFalse(firstRows.stream().anyMatch(row -> second.projectName().equals(row.getName())),
                    "插件必须过滤掉其他租户的项目");

            TenantContext.set(second.tenantId().toString(), second.userId().toString());
            List<ItProjectRow> secondRows = projectMapper.selectAll();
            assertTrue(secondRows.stream().anyMatch(row -> second.projectName().equals(row.getName())));
            assertFalse(secondRows.stream().anyMatch(row -> first.projectName().equals(row.getName())));
        } finally {
            TenantContext.clear();
        }
        assertTrue(projectMapper.selectAll().stream()
                        .noneMatch(row -> first.projectName().equals(row.getName())
                                || second.projectName().equals(row.getName())),
                "无租户上下文时查不到任何业务数据");
    }

    @Test
    void rowLevelSecurityFiltersNonOwnerRole() throws SQLException {
        Tenant first = seed("rls-a");
        Tenant second = seed("rls-b");
        jdbc.execute("do $$ begin if not exists (select 1 from pg_roles where rolname = '" + PROBE_ROLE + "')"
                + " then create role " + PROBE_ROLE + " login password '" + PROBE_PASSWORD + "'; end if; end $$");
        jdbc.execute("grant usage on schema public to " + PROBE_ROLE);
        jdbc.execute("grant select on project, member to " + PROBE_ROLE);

        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), PROBE_ROLE, PROBE_PASSWORD)) {
            assertEquals(List.of(first.projectName()), projectNames(connection, first.tenantId().toString()));
            assertEquals(List.of(second.projectName()), projectNames(connection, second.tenantId().toString()));
            assertEquals(List.of(), projectNames(connection, CmaTenantLineHandler.NO_TENANT));
        }
    }

    private static List<String> projectNames(Connection connection, String tenantId) throws SQLException {
        try (PreparedStatement set = connection.prepareStatement("select set_config('app.tenant_id', ?, false)")) {
            set.setString(1, tenantId);
            set.execute();
        }
        List<String> names = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("select name from project order by name");
             ResultSet rs = query.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    @Test
    void getEndpointsNeverReturnOtherTenantData() {
        Tenant first = seed("api-a");
        Tenant second = seed("api-b");
        String firstToken = login(first);
        String secondToken = login(second);

        JsonNode doc = rest.getForObject("/v3/api-docs", JsonNode.class);
        List<String> paths = new ArrayList<>();
        doc.path("paths").fields().forEachRemaining(entry -> {
            String path = entry.getKey();
            boolean anonymous = path.startsWith("/actuator") || path.startsWith("/v3/api-docs")
                    || path.startsWith("/api/v1/public");
            if (entry.getValue().has("get") && !anonymous) {
                paths.add(path);
            }
        });
        assertFalse(paths.isEmpty(), "至少应检查一个需要认证的 GET 接口");

        for (String path : paths) {
            assertNoLeak(path.replaceAll("\\{[^}]+}", first.projectId().toString()), firstToken, second);
            assertNoLeak(path.replaceAll("\\{[^}]+}", second.projectId().toString()), secondToken, first);
        }
    }

    private void assertNoLeak(String path, String token, Tenant other) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> res = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        String body = res.getBody() == null ? "" : res.getBody();
        for (String marker : other.markers()) {
            assertFalse(body.contains(marker), path + " 泄露了其他租户数据：" + marker);
        }
    }
}
