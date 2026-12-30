package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.node.v1.Heartbeat;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.domain.NodeRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.nio.charset.StandardCharsets;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-08 节点注册与长连接（架构 7.3、3.3）：
 * 注册令牌（TASK 权限、24 小时单次）、CSR 换证书（内置 CA、1 年）、节点列表与注销、
 * 按序号幂等入账、在线状态按 90 秒派生。
 */
class NodeIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @Autowired
    private TestRestTemplate rest;
    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Autowired
    private NodeRegistryService nodeRegistry;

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

    private static String nodesPath(String projectId) {
        return "/api/v1/projects/" + projectId + "/nodes";
    }

    private String createToken(String projectId, String token, String mode) {
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, nodesPath(projectId) + "/registration-tokens", token,
                Map.of("mode", mode));
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("token").asText();
    }

    /** 节点侧生成密钥对与 CSR，私钥不离开节点 */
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

    private ResponseEntity<JsonNode> register(String token, String name, String csrPem) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", token);
        body.put("name", name);
        body.put("csrPem", csrPem);
        return call(HttpMethod.POST, "/api/v1/nodes/register", null, body);
    }

    private static X509Certificate parse(String pem) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(pem.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void registersNodeWithTokenAndIssuesCertificate() throws Exception {
        Account manager = account("register");
        String projectId = createProject(manager, "节点注册项目");
        Account engineer = user(manager.tenantId(), "register-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        String token = createToken(projectId, engineer.token(), "collect");

        ResponseEntity<JsonNode> res = register(token, "采集节点-1", csr());

        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        JsonNode data = res.getBody().path("data");
        UUID nodeId = UUID.fromString(data.path("nodeId").asText());
        assertEquals("collect", data.path("mode").asText());
        assertFalse(data.path("certificatePem").asText().isEmpty());
        assertFalse(data.path("caCertificatePem").asText().isEmpty());

        X509Certificate certificate = parse(data.path("certificatePem").asText());
        X509Certificate ca = parse(data.path("caCertificatePem").asText());
        certificate.verify(ca.getPublicKey());
        assertEquals("CN=" + nodeId, certificate.getSubjectX500Principal().getName());
        assertEquals(ca.getSubjectX500Principal(), certificate.getIssuerX500Principal());
        Instant notAfter = certificate.getNotAfter().toInstant();
        assertTrue(Duration.between(Instant.now(), notAfter).toDays() >= 364, "证书有效期 1 年");
        assertEquals(notAfter, Instant.parse(data.path("expiresAt").asText()).truncatedTo(ChronoUnit.SECONDS),
                "X.509 时间精度为秒");

        // 令牌单次有效
        assertEquals(40001, register(token, "采集节点-2", csr()).getBody().path("code").asInt());
        // 未知令牌
        assertEquals(40001, register("unknown-token", "采集节点-3", csr()).getBody().path("code").asInt());
    }

    @Test
    void rejectsIllegalRegistrationRequests() throws Exception {
        Account manager = account("register-invalid");
        String projectId = createProject(manager, "非法注册项目");
        Account engineer = user(manager.tenantId(), "invalid-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        String token = createToken(projectId, engineer.token(), "collect");

        assertEquals(40001, register(token, "采集节点", "not-a-csr").getBody().path("code").asInt());
        assertEquals(40001, register(token, "采集节点", "").getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, "/api/v1/nodes/register", null,
                Map.of("token", token, "name", "", "csrPem", csr())).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, nodesPath(projectId) + "/registration-tokens", engineer.token(),
                Map.of("mode", "unknown")).getBody().path("code").asInt(), "模式取值受限");
    }

    @Test
    void onlyEngineersManageNodes() throws Exception {
        Account manager = account("perm");
        String projectId = createProject(manager, "节点权限项目");
        Account engineer = user(manager.tenantId(), "perm-engineer");
        Account customer = user(manager.tenantId(), "perm-customer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", customer.email(), "roles", List.of("CUSTOMER")));

        assertEquals(40301, call(HttpMethod.POST, nodesPath(projectId) + "/registration-tokens", manager.token(),
                Map.of("mode", "collect")).getBody().path("code").asInt(), "项目经理无 TASK 权限");
        assertEquals(40301, call(HttpMethod.POST, nodesPath(projectId) + "/registration-tokens", customer.token(),
                Map.of("mode", "collect")).getBody().path("code").asInt(), "客户不可生成注册令牌");
        assertEquals(40101, call(HttpMethod.POST, nodesPath(projectId) + "/registration-tokens", null,
                Map.of("mode", "collect")).getBody().path("code").asInt());

        // 列表：WORKBENCH（工程师、架构师、项目经理可看，客户不可）
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, nodesPath(projectId), manager.token(), null)
                .getStatusCode());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null)
                .getStatusCode());
        assertEquals(40301, call(HttpMethod.GET, nodesPath(projectId), customer.token(), null)
                .getBody().path("code").asInt());
    }

    @Test
    void listsAndRevokesNodesWithinProject() throws Exception {
        Account manager = account("manage");
        String projectId = createProject(manager, "节点管理项目");
        String otherProjectId = createProject(manager, "另一个项目");
        Account engineer = user(manager.tenantId(), "manage-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        call(HttpMethod.POST, "/api/v1/projects/" + otherProjectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        String token = createToken(projectId, engineer.token(), "collect");
        JsonNode registered = register(token, "采集节点-1", csr()).getBody().path("data");
        String nodeId = registered.path("nodeId").asText();

        JsonNode list = call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null).getBody().path("data");

        assertEquals(1, list.size());
        assertEquals(nodeId, list.get(0).path("id").asText());
        assertEquals("采集节点-1", list.get(0).path("name").asText());
        assertEquals("collect", list.get(0).path("mode").asText());
        assertFalse(list.get(0).path("online").asBoolean(), "尚未建立长连接，判定离线");
        assertFalse(list.get(0).path("revoked").asBoolean());
        assertNotNull(list.get(0).path("certExpiresAt").asText());
        JsonNode advertise = list.get(0).path("agentAdvertiseAddr");
        assertTrue(advertise.isNull() || advertise.isMissingNode(), "旧节点未上报 Agent 接入地址时为空");

        assertEquals(0, call(HttpMethod.GET, nodesPath(otherProjectId), engineer.token(), null)
                .getBody().path("data").size(), "节点按项目隔离");
        assertEquals(40401, call(HttpMethod.DELETE, nodesPath(otherProjectId) + "/" + nodeId, engineer.token(), null)
                .getBody().path("code").asInt(), "不能从其他项目注销");

        assertEquals(HttpStatus.OK, call(HttpMethod.DELETE, nodesPath(projectId) + "/" + nodeId, engineer.token(),
                null).getStatusCode());
        assertEquals(40401, call(HttpMethod.DELETE, nodesPath(projectId) + "/" + nodeId, engineer.token(), null)
                .getBody().path("code").asInt(), "重复注销返回 40401");
        assertTrue(call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null).getBody().path("data").get(0)
                .path("revoked").asBoolean());
    }

    @Test
    void recordsEachSequenceOnlyOnce() throws Exception {
        Account manager = account("seq");
        String projectId = createProject(manager, "序号项目");
        Account engineer = user(manager.tenantId(), "seq-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        String token = createToken(projectId, engineer.token(), "collect");
        UUID nodeId = UUID.fromString(register(token, "采集节点-1", csr()).getBody().path("data").path("nodeId")
                .asText());
        NodeRecord node = new NodeRecord(nodeId, manager.tenantId(), UUID.fromString(projectId), "collect",
                "采集节点-1", "1.0.0", "serial", Instant.now().plus(Duration.ofDays(365)), Instant.now(), null, 0,
                null);
        NodeMessage message = NodeMessage.newBuilder().setSeq(42)
                .setHeartbeat(Heartbeat.newBuilder().setTs(Instant.now().getEpochSecond()).setRunningTasks(1))
                .build();

        TenantContext.runAs(manager.tenantId().toString(), null, () -> {
            assertTrue(nodeRegistry.accept(node, message), "首次序号入账");
            assertFalse(nodeRegistry.accept(node, message), "重复序号不再处理");
            assertTrue(nodeRegistry.accept(node, message.toBuilder().setSeq(43).build()), "新序号入账");

            assertEquals(2, jdbc.queryForObject("select count(*) from node_upload where node_id = ?", Integer.class,
                    nodeId), "同一序号只入账一次");
            assertEquals(43L, jdbc.queryForObject("select last_seq from node where id = ?", Long.class, nodeId));
            assertEquals(2, jdbc.queryForObject("select count(*) from node_upload where node_id = ? and kind = ?",
                    Integer.class, nodeId, "HEARTBEAT"));
        });
    }

    @Test
    void derivesOnlineStatusFromLastSeen() throws Exception {
        Account manager = account("online");
        String projectId = createProject(manager, "在线判定项目");
        Account engineer = user(manager.tenantId(), "online-engineer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        String token = createToken(projectId, engineer.token(), "collect");
        UUID nodeId = UUID.fromString(register(token, "采集节点-1", csr()).getBody().path("data").path("nodeId")
                .asText());
        UUID tenantId = manager.tenantId();

        updateLastSeen(tenantId, nodeId, Instant.now());
        assertTrue(call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null).getBody().path("data").get(0)
                .path("online").asBoolean(), "刚收到消息即在线");

        updateLastSeen(tenantId, nodeId, Instant.now().minusSeconds(89));
        assertTrue(call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null).getBody().path("data").get(0)
                .path("online").asBoolean(), "89 秒内仍在线");

        updateLastSeen(tenantId, nodeId, Instant.now().minusSeconds(91));
        assertFalse(call(HttpMethod.GET, nodesPath(projectId), engineer.token(), null).getBody().path("data").get(0)
                .path("online").asBoolean(), "超过 90 秒判定离线");
        assertEquals(tenantId, TenantContext.callAs(tenantId.toString(), null,
                () -> jdbc.queryForObject("select tenant_id from node where id = ?", UUID.class, nodeId)));
    }

    @Test
    void streamsNodeSnapshotAndGuardsAccess() throws Exception {
        Account manager = account("stream");
        String projectId = createProject(manager, "节点推送项目");
        Account engineer = user(manager.tenantId(), "stream-engineer");
        Account customer = user(manager.tenantId(), "stream-customer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", customer.email(), "roles", List.of("CUSTOMER")));
        String token = createToken(projectId, engineer.token(), "collect");
        String nodeId = register(token, "采集节点-1", csr()).getBody().path("data").path("nodeId").asText();

        String streamPath = "/api/v1/stream/nodes?projectId=" + projectId;
        HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();

        HttpResponse<String> forbidden = client.send(streamRequest(streamPath, customer.token()),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, forbidden.statusCode(), forbidden.body());
        assertEquals(40301, new ObjectMapper().readTree(forbidden.body()).path("code").asInt(), "客户不可订阅");

        HttpResponse<String> anonymous = client.send(streamRequest(streamPath, null),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, anonymous.statusCode(), anonymous.body());
        assertEquals(40101, new ObjectMapper().readTree(anonymous.body()).path("code").asInt());

        HttpResponse<InputStream> response = client.send(streamRequest(streamPath, engineer.token()),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
            BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
            String data = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data = line.substring("data:".length()).trim();
                    break;
                }
            }
            assertNotNull(data, "订阅后应立即收到一次快照");
            JsonNode nodes = new ObjectMapper().readTree(data);
            assertEquals(1, nodes.size());
            assertEquals(nodeId, nodes.get(0).path("id").asText());
            assertEquals("采集节点-1", nodes.get(0).path("name").asText());
        }
    }

    @Test
    void exposesRegistrationInfoToWorkbenchRoles() {
        Account manager = account("reginfo");
        String projectId = createProject(manager, "接入信息项目");
        Account engineer = user(manager.tenantId(), "reginfo-engineer");
        Account customer = user(manager.tenantId(), "reginfo-customer");
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", engineer.email(), "roles", List.of("ENGINEER")));
        call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/members", manager.token(),
                Map.of("email", customer.email(), "roles", List.of("CUSTOMER")));

        ResponseEntity<JsonNode> res = call(HttpMethod.GET, nodesPath(projectId) + "/registration-info",
                engineer.token(), null);

        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        assertTrue(res.getBody().path("data").isObject());
        assertEquals(40301, call(HttpMethod.GET, nodesPath(projectId) + "/registration-info", customer.token(), null)
                .getBody().path("code").asInt(), "客户不可查看接入信息");
    }

    private void updateLastSeen(UUID tenantId, UUID nodeId, Instant at) {
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "update node set last_seen = ? where id = ?", java.sql.Timestamp.from(at), nodeId));
    }

    private HttpRequest streamRequest(String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .version(HttpClient.Version.HTTP_1_1)
                .header("Accept", "text/event-stream, application/json")
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder.build();
    }
}
