package com.cma.it;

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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台/租户管理员开通账号完整闭环：
 * bootstrap 平台管理员 → 创建客户租户与首个租户管理员 → 激活登录 → 租户管理员开通服务方账号 → 激活登录
 * → 项目经理邀请服务方成员进入项目；覆盖跨租户隔离、管理接口权限、重发撤销旧链接与审计。
 */
class AdminProvisioningIT extends IntegrationTestBase {

    private static final String ACTIVATION_PASSWORD = "activated-password-1";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> login(String email, String password) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", password);
        return call(HttpMethod.POST, "/api/v1/auth/login", null, body);
    }

    private JsonNode loginOk(String email, String password) {
        ResponseEntity<JsonNode> res = login(email, password);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        assertEquals(0, res.getBody().path("code").asInt());
        return res.getBody().path("data");
    }

    private ResponseEntity<JsonNode> accept(String activationUrl, String password) {
        String token = activationUrl.substring(activationUrl.lastIndexOf('/') + 1);
        return call(HttpMethod.POST, "/api/v1/auth/invitations/" + token + "/accept", null,
                Map.of("password", password));
    }

    @Test
    void fullProvisioningLoopAndIsolation() {
        // bootstrap 幂等：仅一个平台租户与一个平台管理员
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from tenant where kind = 'platform'", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from app_user where admin_level = 'PLATFORM_ADMIN'", Integer.class));

        JsonNode platformLogin = loginOk(PLATFORM_ADMIN_EMAIL, PLATFORM_ADMIN_PASSWORD);
        assertEquals("PLATFORM_ADMIN", platformLogin.path("user").path("adminLevel").asText());
        String platformToken = platformLogin.path("accessToken").asText();

        // 平台管理员：创建客户租户与首个租户管理员
        String tenantName = "客户租户-" + UUID.randomUUID();
        String adminEmail = "tenant-admin-" + UUID.randomUUID() + "@example.com";
        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("name", tenantName);
        createBody.put("adminEmail", adminEmail);
        createBody.put("adminName", "租户管理员");
        ResponseEntity<JsonNode> created = call(HttpMethod.POST, "/api/v1/platform/tenants",
                platformToken, createBody);
        assertEquals(HttpStatus.OK, created.getStatusCode(), String.valueOf(created.getBody()));
        JsonNode createdData = created.getBody().path("data");
        String tenantId = createdData.path("tenantId").asText();
        String adminUserId = createdData.path("admin").path("id").asText();
        assertEquals("TENANT_ADMIN", createdData.path("admin").path("adminLevel").asText());
        assertFalse(createdData.path("admin").path("activated").asBoolean());
        String firstUrl = createdData.path("activationUrl").asText();
        assertFalse(firstUrl.isBlank());
        assertFalse(createdData.path("mailSent").asBoolean(), "未配置 SMTP 时提示手工转发");

        // 租户列表带出管理员邮箱与未激活状态
        ResponseEntity<JsonNode> tenants = call(HttpMethod.GET, "/api/v1/platform/tenants", platformToken, null);
        JsonNode listed = null;
        for (JsonNode item : tenants.getBody().path("data")) {
            if (tenantId.equals(item.path("id").asText())) listed = item;
        }
        org.junit.jupiter.api.Assertions.assertNotNull(listed);
        assertEquals(adminEmail, listed.path("adminEmail").asText());
        assertFalse(listed.path("adminActivated").asBoolean());

        // 重发撤销旧链接：旧链接失效、新链接可用
        ResponseEntity<JsonNode> resend = call(HttpMethod.POST,
                "/api/v1/platform/tenants/" + tenantId + "/admins/" + adminUserId + "/resend-activation",
                platformToken, null);
        assertEquals(HttpStatus.OK, resend.getStatusCode(), String.valueOf(resend.getBody()));
        String secondUrl = resend.getBody().path("data").path("activationUrl").asText();
        assertEquals(40001, accept(firstUrl, ACTIVATION_PASSWORD).getBody().path("code").asInt(),
                "重发后旧激活链接失效");
        ResponseEntity<JsonNode> adminAccepted = accept(secondUrl, ACTIVATION_PASSWORD);
        assertEquals(HttpStatus.OK, adminAccepted.getStatusCode(), String.valueOf(adminAccepted.getBody()));
        JsonNode adminTokens = adminAccepted.getBody().path("data");
        assertEquals("TENANT_ADMIN", adminTokens.path("user").path("adminLevel").asText());
        String tenantAdminToken = adminTokens.path("accessToken").asText();
        assertEquals(40001, accept(secondUrl, ACTIVATION_PASSWORD).getBody().path("code").asInt(),
                "激活链接一次性有效");
        assertEquals(40901, call(HttpMethod.POST,
                "/api/v1/platform/tenants/" + tenantId + "/admins/" + adminUserId + "/resend-activation",
                platformToken, null).getBody().path("code").asInt(), "已激活账号不能重发");

        // 管理接口权限隔离：平台管理员不能调用租户接口，租户管理员不能调用平台接口
        assertEquals(40301, call(HttpMethod.GET, "/api/v1/tenant/accounts", platformToken, null)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, "/api/v1/platform/tenants", tenantAdminToken, null)
                .getBody().path("code").asInt());

        // 租户管理员开通服务方账号
        String engineerEmail = "engineer-" + UUID.randomUUID() + "@example.com";
        Map<String, Object> accountBody = new LinkedHashMap<>();
        accountBody.put("email", engineerEmail);
        accountBody.put("name", "交付工程师");
        ResponseEntity<JsonNode> accountCreated = call(HttpMethod.POST, "/api/v1/tenant/accounts",
                tenantAdminToken, accountBody);
        assertEquals(HttpStatus.OK, accountCreated.getStatusCode(), String.valueOf(accountCreated.getBody()));
        JsonNode accountData = accountCreated.getBody().path("data");
        String engineerId = accountData.path("account").path("id").asText();
        assertTrue(accountData.path("account").path("adminLevel").isNull());
        assertFalse(accountData.path("account").path("activated").asBoolean());
        String engineerUrl = accountData.path("activationUrl").asText();

        // 重复邮箱 40901
        assertEquals(40901, call(HttpMethod.POST, "/api/v1/tenant/accounts", tenantAdminToken, accountBody)
                .getBody().path("code").asInt());

        // 本租户账号列表包含租户管理员与服务方账号
        JsonNode accounts = call(HttpMethod.GET, "/api/v1/tenant/accounts", tenantAdminToken, null)
                .getBody().path("data");
        assertEquals(2, accounts.size());
        boolean hasEngineer = false;
        for (JsonNode account : accounts) {
            if (engineerEmail.equals(account.path("email").asText())) hasEngineer = true;
        }
        assertTrue(hasEngineer);

        // 重发服务方账号激活链接并激活登录
        ResponseEntity<JsonNode> resendEngineer = call(HttpMethod.POST,
                "/api/v1/tenant/accounts/" + engineerId + "/resend-activation", tenantAdminToken, null);
        assertEquals(HttpStatus.OK, resendEngineer.getStatusCode(), String.valueOf(resendEngineer.getBody()));
        String newEngineerUrl = resendEngineer.getBody().path("data").path("activationUrl").asText();
        assertEquals(40001, accept(engineerUrl, ACTIVATION_PASSWORD).getBody().path("code").asInt(),
                "重发后旧服务方激活链接失效");
        ResponseEntity<JsonNode> engineerAccepted = accept(newEngineerUrl, ACTIVATION_PASSWORD);
        assertEquals(HttpStatus.OK, engineerAccepted.getStatusCode(), String.valueOf(engineerAccepted.getBody()));
        JsonNode engineerTokens = engineerAccepted.getBody().path("data");
        assertTrue(engineerTokens.path("user").path("adminLevel").isNull());
        String engineerToken = engineerTokens.path("accessToken").asText();
        assertEquals(40301, call(HttpMethod.GET, "/api/v1/tenant/accounts", engineerToken, null)
                .getBody().path("code").asInt(), "普通账号不能调用租户管理接口");

        // 第二个租户的租户管理员：无法查看/重发其他租户账号（路径不接收 tenantId）
        String otherAdminEmail = "tenant-admin-" + UUID.randomUUID() + "@example.com";
        Map<String, Object> otherBody = new LinkedHashMap<>();
        otherBody.put("name", "另一客户租户");
        otherBody.put("adminEmail", otherAdminEmail);
        otherBody.put("adminName", "另一管理员");
        JsonNode otherCreated = call(HttpMethod.POST, "/api/v1/platform/tenants", platformToken, otherBody)
                .getBody().path("data");
        String otherAcceptedUrl = otherCreated.path("activationUrl").asText();
        JsonNode otherAdminTokens = accept(otherAcceptedUrl, ACTIVATION_PASSWORD).getBody().path("data");
        String otherAdminToken = otherAdminTokens.path("accessToken").asText();
        assertEquals(40401, call(HttpMethod.POST,
                "/api/v1/tenant/accounts/" + engineerId + "/resend-activation", otherAdminToken, null)
                .getBody().path("code").asInt(), "租户管理员不能操作其他租户账号");

        // 项目经理（本租户，由租户管理员以 PM 身份创建项目）邀请已激活服务方成员为 ENGINEER
        Map<String, Object> projectBody = new LinkedHashMap<>();
        projectBody.put("name", "服务方项目");
        projectBody.put("customer", "客户");
        projectBody.put("clouds", List.of("aliyun"));
        projectBody.put("startDate", "2026-01-01");
        projectBody.put("endDate", "2026-06-30");
        ResponseEntity<JsonNode> projectRes = call(HttpMethod.POST, "/api/v1/projects", tenantAdminToken,
                projectBody);
        assertEquals(HttpStatus.OK, projectRes.getStatusCode(), String.valueOf(projectRes.getBody()));
        String projectId = projectRes.getBody().path("data").path("id").asText();
        Map<String, Object> inviteBody = new LinkedHashMap<>();
        inviteBody.put("email", engineerEmail);
        inviteBody.put("roles", List.of("ENGINEER"));
        ResponseEntity<JsonNode> invited = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/members", tenantAdminToken, inviteBody);
        assertEquals(HttpStatus.OK, invited.getStatusCode(), String.valueOf(invited.getBody()));
        assertEquals("ENGINEER", invited.getBody().path("data").path("member").path("roles").get(0).asText());

        JsonNode engineerProjects = call(HttpMethod.GET, "/api/v1/projects", engineerToken, null)
                .getBody().path("data");
        assertEquals(1, engineerProjects.size());
        assertEquals(projectId, engineerProjects.get(0).path("id").asText());
        assertEquals("ENGINEER", engineerProjects.get(0).path("roles").get(0).asText());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, "/api/v1/projects/" + projectId, engineerToken, null)
                .getStatusCode());

        // 平台管理员不自动获得任何租户项目数据权限
        assertEquals(40301, call(HttpMethod.GET, "/api/v1/projects/" + projectId, platformToken, null)
                .getBody().path("code").asInt());

        String accountsPath = "/api/v1/tenant/accounts";
        String pending = UUID.randomUUID() + "@example.com";
        assertEquals(0, call(HttpMethod.POST, accountsPath, tenantAdminToken,
                Map.of("name", "待激活", "email", pending)).getBody().path("code").asInt());
        String members = "/api/v1/projects/" + projectId + "/members";
        assertEquals(40001, call(HttpMethod.POST, members, tenantAdminToken,
                Map.of("email", pending, "roles", List.of("PM"))).getBody().path("code").asInt());
        String customer = UUID.randomUUID() + "@example.com";
        JsonNode invite = call(HttpMethod.POST, members, tenantAdminToken,
                Map.of("email", customer, "roles", List.of("CUSTOMER"))).getBody().path("data");
        String customerId = invite.path("member").path("userId").asText();
        assertEquals(40401, call(HttpMethod.POST, accountsPath + "/" + customerId + "/resend-activation",
                tenantAdminToken, null).getBody().path("code").asInt());
        String link = invite.path("inviteUrl").asText();
        UUID shadow = UUID.randomUUID();
        jdbc.update("insert into account_activation(id,tenant_id,user_id,token_hash,expires_at,created_by)"
                        + " values (?,?,?,?,now() + interval '1 day',?)",
                shadow, UUID.fromString(tenantId), UUID.fromString(customerId),
                com.cma.common.TokenDigests.sha256Hex(shadow.toString()), UUID.fromString(adminUserId));
        assertEquals(40001, accept(shadow.toString(), ACTIVATION_PASSWORD).getBody().path("code").asInt());
        JsonNode customerLogin = accept(link, ACTIVATION_PASSWORD).getBody().path("data");
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "select revoked_at is not null from account_activation where id=?", Boolean.class, shadow));
        assertTrue(customerLogin.path("user").path("customerAccount").asBoolean());
        assertEquals(40001, accept(link, "another-password").getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.POST, "/api/v1/projects", customerLogin.path("accessToken").asText(),
                projectBody).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.PUT, members + "/" + customerId, tenantAdminToken,
                Map.of("roles", List.of("ENGINEER"))).getBody().path("code").asInt());

        String platformLogs = "/api/v1/platform/audit-logs?action=TENANT_CREATE";
        String tenantLogs = "/api/v1/tenant/audit-logs?action=ACCOUNT_CREATE";
        assertEquals(40301, call(HttpMethod.GET, platformLogs, tenantAdminToken, null).getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, tenantLogs, platformToken, null).getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, tenantLogs, engineerToken, null).getBody().path("code").asInt());
        assertEquals(2, call(HttpMethod.GET, tenantLogs, tenantAdminToken, null)
                .getBody().path("data").path("total").asInt());
        assertEquals(0, call(HttpMethod.GET, tenantLogs, otherAdminToken, null)
                .getBody().path("data").path("total").asInt());
        assertTrue(call(HttpMethod.GET, platformLogs, platformToken, null)
                .getBody().path("data").path("total").asInt() >= 2);
        assertEquals(0, call(HttpMethod.GET, "/api/v1/tenant/audit-logs?action=PROJECT_CREATE", tenantAdminToken, null)
                .getBody().path("data").path("total").asInt());

        // 管理员操作审计
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'TENANT_CREATE' and target = ?", Integer.class,
                tenantId));
        assertEquals(3, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'ACCOUNT_CREATE' and detail ->> 'tenantId' = ?",
                Integer.class, tenantId));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'ACTIVATION_RESEND' and target = ?", Integer.class,
                engineerId));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'ACTIVATION_RESEND' and target = ?", Integer.class,
                adminUserId));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'ACCOUNT_ACTIVATED' and target = ?", Integer.class,
                adminEmail));
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from audit_log where action = 'PLATFORM_ADMIN_BOOTSTRAP'", Integer.class));
    }

    @Test
    void assignOnlyFirstAdminToExistingTenant() {
        String platform = loginOk(PLATFORM_ADMIN_EMAIL, PLATFORM_ADMIN_PASSWORD).path("accessToken").asText();
        UUID tenant = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        String email = user + "@example.com";
        jdbc.update("insert into tenant(id, name) values (?, '存量'), (?, '另一租户')", tenant, another);
        jdbc.update("insert into app_user(id, tenant_id, email, name, password_hash)"
                + " select ?, ?, ?, '服务方', password_hash from app_user where admin_level='PLATFORM_ADMIN'",
                user, tenant, email);
        String url = "/api/v1/platform/tenants/" + tenant + "/admins";
        String other = "/api/v1/platform/tenants/" + another + "/admins";
        Map<String, Object> assign = Map.of("email", email, "existing", true);
        assertEquals(40001, call(HttpMethod.POST, other, platform, assign).getBody().path("code").asInt());
        assertEquals(40901, call(HttpMethod.POST, url, platform,
                Map.of("email", email, "name", "重复", "existing", false)).getBody().path("code").asInt());
        JsonNode assigned = call(HttpMethod.POST, url, platform, assign).getBody();
        assertEquals(0, assigned.path("code").asInt());
        assertFalse(assigned.path("data").path("activationUrl").isTextual());
        assertEquals("TENANT_ADMIN", loginOk(email, PLATFORM_ADMIN_PASSWORD).path("user").path("adminLevel").asText());
        assertEquals(40901, call(HttpMethod.POST, url, platform, assign).getBody().path("code").asInt());
        String newAdmin = another + "@example.com";
        JsonNode created = call(HttpMethod.POST, other, platform,
                Map.of("email", newAdmin, "name", "新管理员", "existing", false)).getBody().path("data");
        assertFalse(created.path("mailSent").asBoolean());
        JsonNode newUser = accept(created.path("activationUrl").asText(), ACTIVATION_PASSWORD)
                .getBody().path("data").path("user");
        assertEquals(another.toString(), newUser.path("tenantId").asText());
        assertEquals("TENANT_ADMIN", newUser.path("adminLevel").asText());
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_log where action='TENANT_ADMIN_ASSIGN'"
                + " and target=?", Integer.class, user.toString()));
    }

    @Test
    void databaseRejectsAnotherPlatformAdminWithDifferentEmail() {
        assertEquals(0, jdbc.update("insert into app_user(id, tenant_id, email, name, admin_level)"
                + " select ?, id, ?, '重复', 'PLATFORM_ADMIN' from tenant where kind='platform' on conflict do nothing",
                UUID.randomUUID(), UUID.randomUUID() + "@example.com"));
    }

    @Test
    void twoConcurrentFirstAdminAssignmentsAndActivationsHaveOnlyOneWinner() throws Exception {
        String platform = loginOk(PLATFORM_ADMIN_EMAIL, PLATFORM_ADMIN_PASSWORD).path("accessToken").asText();
        UUID tenant = UUID.randomUUID();
        jdbc.update("insert into tenant(id,name) values (?, '存量并发测试')", tenant);
        String path = "/api/v1/platform/tenants/" + tenant + "/admins";
        var requests = List.of("one", "two").stream().map(name -> CompletableFuture.supplyAsync(() ->
                call(HttpMethod.POST, path, platform, Map.of("email", name + "@example.org",
                        "name", name, "existing", false)).getBody())).toList();
        var left = requests.get(0).get(15, TimeUnit.SECONDS);
        var right = requests.get(1).get(15, TimeUnit.SECONDS);
        assertEquals(List.of(0, 40901), List.of(left, right).stream().map(r -> r.path("code").asInt()).sorted().toList());
        String link = (left.path("code").asInt() == 0 ? left : right).path("data").path("activationUrl").asText();
        var a = CompletableFuture.supplyAsync(() -> accept(link, ACTIVATION_PASSWORD));
        var b = CompletableFuture.supplyAsync(() -> accept(link, ACTIVATION_PASSWORD));
        assertEquals(List.of(0, 40001), List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)).stream()
                .map(r -> r.getBody().path("code").asInt()).sorted().toList());
    }
}
