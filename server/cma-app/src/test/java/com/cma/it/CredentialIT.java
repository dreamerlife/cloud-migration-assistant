package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.discovery.app.CredentialService;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.CredentialStoreRequest;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import com.cma.nodegateway.domain.NodeSession;
import com.fasterxml.jackson.databind.JsonNode;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.StringWriter;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-01 凭据流转（PRD 第 4 章安全、D-11 审计、PJ-05）：
 * 控制台只存别名与元数据、明文经节点 mTLS 流下发并由节点确认、节点离线/失败结构化错误且不落库、
 * 权限与跨租户/跨项目隔离、归档只读、审计与日志/数据库无明文、任务完成后自动删除。
 */
@ExtendWith(OutputCaptureExtension.class)
class CredentialIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Autowired
    private NodeSessionRegistry sessions;
    @Autowired
    private NodeRegistryService nodeRegistry;
    @Autowired
    private NodeRepository nodeRepository;
    @Autowired
    private CredentialService credentialService;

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

    private static String csr() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keyPair = generator.generateKeyPair();
        PKCS10CertificationRequest request = new JcaPKCS10CertificationRequestBuilder(
                new X500Name("CN=pending-node"), keyPair.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withECDSA")
                        .setProvider(BouncyCastleProvider.PROVIDER_NAME).build(keyPair.getPrivate()));
        StringWriter buffer = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(buffer)) {
            writer.writeObject(request);
        }
        return buffer.toString();
    }

    private String registerNode(String projectId, Account engineer, String mode) throws Exception {
        ResponseEntity<JsonNode> tokenRes = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/nodes/registration-tokens", engineer.token(),
                Map.of("mode", mode));
        assertEquals(HttpStatus.OK, tokenRes.getStatusCode(), String.valueOf(tokenRes.getBody()));
        String token = tokenRes.getBody().path("data").path("token").asText();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", token);
        body.put("name", "采集节点-1");
        body.put("csrPem", csr());
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/nodes/register", null, body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("nodeId").asText();
    }

    /** 模拟在线节点：捕获控制台下发消息，并把 CredentialResponse 经 NodeRegistryService 回传 */
    private final class FakeNode {
        final UUID nodeId;
        final UUID tenantId;
        final List<ConsoleMessage> received = new CopyOnWriteArrayList<>();
        volatile boolean storeOk = true;
        volatile boolean deleteOk = true;
        volatile boolean reply = true;

        FakeNode(UUID tenantId, String nodeId) {
            this.nodeId = UUID.fromString(nodeId);
            this.tenantId = tenantId;
        }

        void connect() {
            sessions.register(new NodeSession(nodeId.toString(), "collect", "1.0.0", "cma.node.v1", Instant.now()),
                    () -> { }, message -> {
                        received.add(message);
                        if (!reply) {
                            return true;
                        }
                        CredentialResponse response;
                        if (message.hasCredentialStoreRequest()) {
                            CredentialStoreRequest request = message.getCredentialStoreRequest();
                            response = CredentialResponse.newBuilder()
                                    .setRequestId(request.getRequestId())
                                    .setAlias(request.getAlias())
                                    .setAction("store")
                                    .setOk(storeOk)
                                    .setStoredVersion(request.getCredentialVersion())
                                    .setError(storeOk ? "" : "credentials: vault write failed")
                                    .build();
                        } else if (message.hasCredentialDeleteRequest()) {
                            response = CredentialResponse.newBuilder()
                                    .setRequestId(message.getCredentialDeleteRequest().getRequestId())
                                    .setAlias(message.getCredentialDeleteRequest().getAlias())
                                    .setAction("delete")
                                    .setOk(deleteOk)
                                    .setError(deleteOk ? "" : "credentials: vault delete failed")
                                    .build();
                        } else {
                            return true;
                        }
                        NodeRecord node = TenantContext.callAs(tenantId.toString(), null,
                                () -> nodeRepository.findById(nodeId).orElseThrow());
                        NodeMessage responseMessage = NodeMessage.newBuilder()
                                .setCredentialResponse(response).build();
                        TenantContext.runAs(tenantId.toString(), nodeId.toString(),
                                () -> nodeRegistry.accept(node, responseMessage));
                        return true;
                    });
        }

        void disconnect() {
            sessions.close(nodeId.toString());
        }
    }

    private String credentialsPath(String projectId) {
        return "/api/v1/projects/" + projectId + "/credentials";
    }

    private Map<String, Object> saveBody(String alias, String nodeId, String type, String username, String secret,
                                         String passphrase, boolean autoDelete) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alias", alias);
        body.put("nodeId", nodeId);
        body.put("type", type);
        body.put("username", username);
        body.put("secret", secret);
        if (passphrase != null) {
            body.put("passphrase", passphrase);
        }
        body.put("autoDelete", autoDelete);
        return body;
    }

    @Test
    void savesListsDeletesAndNeverPersistsOrLogsPlaintext(CapturedOutput output) throws Exception {
        Account manager = account("flow");
        String projectId = createProject(manager, "凭据流转项目");
        Account engineer = member(manager, projectId, "ENGINEER", "flow-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), nodeId);
        node.connect();
        String marker = "S3CR3T-MARKER-" + UUID.randomUUID();

        ResponseEntity<JsonNode> saved = call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_password", "readonly", marker, null, true));

        assertEquals(HttpStatus.OK, saved.getStatusCode(), String.valueOf(saved.getBody()));
        JsonNode data = saved.getBody().path("data");
        assertEquals("prod-ssh", data.path("alias").asText());
        assertEquals("ssh_password", data.path("type").asText());
        assertEquals(nodeId, data.path("nodeId").asText());
        assertTrue(data.path("autoDelete").asBoolean());
        assertNotNull(data.path("createdAt").asText());
        assertFalse(saved.getBody().toString().contains(marker), "响应不得包含凭据明文");

        assertEquals(1, node.received.size());
        CredentialStoreRequest sent = node.received.get(0).getCredentialStoreRequest();
        assertEquals("prod-ssh", sent.getAlias());
        assertEquals("ssh_password", sent.getType());
        assertEquals("readonly", sent.getUsername());
        assertEquals(marker, sent.getSecret().toStringUtf8());
        assertTrue(sent.getAutoDelete());
        assertFalse(sent.getRequestId().isEmpty());

        ResponseEntity<JsonNode> list = call(HttpMethod.GET, credentialsPath(projectId), engineer.token(), null);
        assertEquals(HttpStatus.OK, list.getStatusCode(), String.valueOf(list.getBody()));
        assertEquals(1, list.getBody().path("data").size());
        assertEquals("prod-ssh", list.getBody().path("data").get(0).path("alias").asText());
        assertFalse(list.getBody().toString().contains(marker), "列表不得包含凭据明文");

        assertNoPlaintextInDatabase(marker);
        assertFalse(output.getAll().contains(marker), "日志中不得出现凭据明文");
        assertEquals("CREDENTIAL_USE", jdbc.queryForObject(
                "select action from audit_log where project_id = ? order by created_at desc limit 1", String.class,
                UUID.fromString(projectId)));
        String auditDetail = jdbc.queryForObject(
                "select detail::text from audit_log where project_id = ? order by created_at desc limit 1",
                String.class, UUID.fromString(projectId));
        assertFalse(auditDetail.contains(marker), "审计详情不得包含凭据明文");
        assertTrue(auditDetail.contains("prod-ssh"));

        ResponseEntity<JsonNode> deleted = call(HttpMethod.DELETE, credentialsPath(projectId) + "/prod-ssh",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, deleted.getStatusCode(), String.valueOf(deleted.getBody()));
        assertEquals(2, node.received.size());
        assertEquals("prod-ssh", node.received.get(1).getCredentialDeleteRequest().getAlias());
        assertEquals(0, call(HttpMethod.GET, credentialsPath(projectId), engineer.token(), null)
                .getBody().path("data").size());
        assertEquals(0, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));
    }

    @Test
    void offlineAndNodeFailureReturnStructuredErrorsWithoutPersisting() throws Exception {
        Account manager = account("failure");
        String projectId = createProject(manager, "凭据失败项目");
        Account engineer = member(manager, projectId, "ENGINEER", "failure-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        String marker = "S3CR3T-MARKER-" + UUID.randomUUID();

        // 节点未建立长连接：离线
        ResponseEntity<JsonNode> offline = call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_key", "readonly", marker, "pass", false));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, offline.getStatusCode());
        assertEquals(50301, offline.getBody().path("code").asInt());
        assertFalse(offline.getBody().toString().contains(marker));
        assertEquals(0, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));

        // 节点在线但确认失败
        FakeNode node = new FakeNode(manager.tenantId(), nodeId);
        node.storeOk = false;
        node.connect();
        ResponseEntity<JsonNode> failed = call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_key", "readonly", marker, "pass", false));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failed.getStatusCode());
        assertEquals(50303, failed.getBody().path("code").asInt());
        assertFalse(failed.getBody().toString().contains(marker));
        assertEquals(0, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from audit_log where project_id = ? and action = 'CREDENTIAL_USE'", Integer.class,
                UUID.fromString(projectId)));

        // 恢复正常后保存成功；节点离线时删除失败且元数据保留
        node.storeOk = true;
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_key", "readonly", marker, "pass", false)).getStatusCode());
        node.disconnect();
        ResponseEntity<JsonNode> deleteOffline = call(HttpMethod.DELETE, credentialsPath(projectId) + "/prod-ssh",
                engineer.token(), null);
        assertEquals(50301, deleteOffline.getBody().path("code").asInt());
        assertEquals(1, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)), "节点未确认删除时保留元数据，可重试");

        FakeNode back = new FakeNode(manager.tenantId(), nodeId);
        back.connect();
        assertEquals(HttpStatus.OK, call(HttpMethod.DELETE, credentialsPath(projectId) + "/prod-ssh",
                engineer.token(), null).getStatusCode());
    }

    @Test
    void enforcesPermissionsProjectIsolationAndArchiveReadonly() throws Exception {
        Account manager = account("perm");
        String projectId = createProject(manager, "凭据权限项目");
        Account engineer = member(manager, projectId, "ENGINEER", "perm-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "perm-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "perm-customer");
        Account outsider = account("outsider");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), nodeId);
        node.connect();

        Map<String, Object> body = saveBody("prod-ssh", nodeId, "ssh_password", "readonly", "secret-value", null,
                false);
        assertEquals(40301, call(HttpMethod.POST, credentialsPath(projectId), manager.token(), body)
                .getBody().path("code").asInt(), "项目经理无 TASK 权限");
        assertEquals(40301, call(HttpMethod.POST, credentialsPath(projectId), architect.token(), body)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.POST, credentialsPath(projectId), customer.token(), body)
                .getBody().path("code").asInt());
        assertEquals(40101, call(HttpMethod.POST, credentialsPath(projectId), null, body)
                .getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(), body)
                .getStatusCode());

        for (Account viewer : List.of(manager, engineer, architect, customer)) {
            assertEquals(HttpStatus.OK, call(HttpMethod.GET, credentialsPath(projectId), viewer.token(), null)
                    .getStatusCode(), "VIEW 可查看凭据别名");
        }
        assertEquals(40301, call(HttpMethod.GET, credentialsPath(projectId), outsider.token(), null)
                .getBody().path("code").asInt(), "非项目成员不可查看");

        // 跨项目：另一项目不能看到凭据，也不能使用本项目节点
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "other-engineer");
        assertEquals(0, call(HttpMethod.GET, credentialsPath(otherProjectId), otherEngineer.token(), null)
                .getBody().path("data").size());
        assertEquals(40401, call(HttpMethod.POST, credentialsPath(otherProjectId), otherEngineer.token(), body)
                .getBody().path("code").asInt(), "不能跨项目使用节点保存凭据");

        // 归档只读：写接口 40302，读接口仍可访问
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(40302, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("new-alias", nodeId, "ssh_password", "u", "s", null, false))
                .getBody().path("code").asInt());
        assertEquals(40302, call(HttpMethod.DELETE, credentialsPath(projectId) + "/prod-ssh", engineer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, credentialsPath(projectId), engineer.token(), null)
                .getStatusCode());
    }

    @Test
    void updatesSameNodeRejectsNodeChangeAndAutoDeletesAfterTask() throws Exception {
        Account manager = account("update");
        String projectId = createProject(manager, "凭据更新项目");
        Account engineer = member(manager, projectId, "ENGINEER", "update-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), nodeId);
        node.connect();

        assertEquals(HttpStatus.OK, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_password", "readonly", "first-secret", null, false))
                .getStatusCode());
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", nodeId, "ssh_key", "readonly", "second-secret", "pass", true))
                .getStatusCode());
        assertEquals(1, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));
        assertEquals("ssh_key", jdbc.queryForObject(
                "select credential_type from credential where project_id = ? and alias = 'prod-ssh'", String.class,
                UUID.fromString(projectId)));
        assertTrue(jdbc.queryForObject(
                "select auto_delete from credential where project_id = ? and alias = 'prod-ssh'", Boolean.class,
                UUID.fromString(projectId)));
        assertEquals(2, node.received.size(), "更新同一节点会重新下发覆盖");

        // 同一别名绑定到其他节点：冲突，需先删除
        String secondNodeId = registerNode(projectId, engineer, "collect");
        assertEquals(40901, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("prod-ssh", secondNodeId, "ssh_password", "u", "s", null, false))
                .getBody().path("code").asInt());

        // 自动删除：autoDelete=true 时任务完成后删除节点与控制台元数据
        String oldVersion = node.received.getFirst().getCredentialStoreRequest().getCredentialVersion();
        String version = node.received.get(1).getCredentialStoreRequest().getCredentialVersion();
        assertFalse(version.isBlank());
        assertFalse(version.equals(oldVersion));
        int before = node.received.size();
        assertFalse(TenantContext.callAs(manager.tenantId().toString(), manager.userId().toString(),
                () -> credentialService.releaseAfterTask(manager.tenantId(), UUID.fromString(projectId),
                        manager.userId(), "prod-ssh", oldVersion)));
        assertEquals(before, node.received.size());
        boolean released = TenantContext.callAs(manager.tenantId().toString(), manager.userId().toString(),
                () -> credentialService.releaseAfterTask(manager.tenantId(), UUID.fromString(projectId),
                        manager.userId(), "prod-ssh", version));
        assertTrue(released);
        assertEquals(version, node.received.getLast().getCredentialDeleteRequest().getExpectedVersion());
        assertFalse(oldVersion.isBlank());
        assertEquals(before + 1, node.received.size());
        assertEquals("prod-ssh", node.received.get(node.received.size() - 1).getCredentialDeleteRequest().getAlias());
        assertEquals(0, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));
        assertEquals("auto_delete", jdbc.queryForObject(
                "select detail->>'action' from audit_log where project_id = ? and action = 'CREDENTIAL_USE'"
                        + " order by created_at desc limit 1", String.class, UUID.fromString(projectId)));

        // autoDelete=false 时任务完成不删除
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("keep-ssh", nodeId, "ssh_password", "readonly", "keep-secret", null, false))
                .getStatusCode());
        assertFalse(TenantContext.callAs(manager.tenantId().toString(), manager.userId().toString(),
                () -> credentialService.releaseAfterTask(manager.tenantId(), UUID.fromString(projectId),
                        manager.userId(), "keep-ssh", node.received.getLast().getCredentialStoreRequest().getCredentialVersion())));
        assertEquals(1, jdbc.queryForObject("select count(*) from credential where project_id = ?", Integer.class,
                UUID.fromString(projectId)));
    }

    @Test
    void validatesRequestFields() throws Exception {
        Account manager = account("validate");
        String projectId = createProject(manager, "凭据校验项目");
        Account engineer = member(manager, projectId, "ENGINEER", "validate-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), nodeId);
        node.connect();

        assertEquals(40001, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("bad alias", nodeId, "ssh_password", "u", "s", null, false))
                .getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("a", nodeId, "unknown_type", "u", "s", null, false))
                .getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, credentialsPath(projectId), engineer.token(),
                saveBody("a", nodeId, "ssh_password", "u", "", null, false))
                .getBody().path("code").asInt());
        assertEquals(40401, call(HttpMethod.DELETE, credentialsPath(projectId) + "/missing", engineer.token(), null)
                .getBody().path("code").asInt());
        assertTrue(node.received.isEmpty(), "校验失败不应下发到节点");
    }

    private void assertNoPlaintextInDatabase(String marker) {
        List<String> tables = jdbc.queryForList(
                "select tablename from pg_tables where schemaname = 'public'", String.class);
        assertFalse(tables.isEmpty());
        for (String table : tables) {
            String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
            Integer count = jdbc.queryForObject(
                    "select count(*) from " + quoted + " t where row_to_json(t)::text like ?", Integer.class,
                    "%" + marker + "%");
            assertEquals(0, count, "凭据明文出现在数据库表 " + table);
        }
    }
}
