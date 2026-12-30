package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialDeleteRequest;
import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.CredentialStoreRequest;
import com.cma.node.v1.HostBatch;
import com.cma.node.v1.HostRecord;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.protobuf.ByteString;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-08 权限不足补全（D-07，PRD 3.2.3/3.3.1）：
 * sudoers 片段受权下载（仅 4 条只读命令、客户 40303、非成员 40301、归档只读可访问）；
 * SSH 采集 gaps 标记「依赖不完整」、授权后重采清除；与 Agent 无 eBPF 回退共存时仅在两者均解决后移除标记。
 */
class PermissionGapIT extends IntegrationTestBase {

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

    private ResponseEntity<String> getText(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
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

    private String registerNode(String projectId, Account engineer) throws Exception {
        ResponseEntity<JsonNode> tokenRes = call(HttpMethod.POST,
                "/api/v1/projects/" + projectId + "/nodes/registration-tokens", engineer.token(),
                Map.of("mode", "collect"));
        assertEquals(HttpStatus.OK, tokenRes.getStatusCode(), String.valueOf(tokenRes.getBody()));
        String token = tokenRes.getBody().path("data").path("token").asText();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", token);
        body.put("name", "采集节点");
        body.put("csrPem", csr());
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/nodes/register", null, body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("nodeId").asText();
    }

    private final class FakeNode {
        final UUID nodeId;
        final UUID tenantId;
        final UUID projectId;
        final List<CollectTask> receivedTasks = new java.util.concurrent.CopyOnWriteArrayList<>();

        FakeNode(UUID tenantId, UUID projectId, String nodeId) {
            this.nodeId = UUID.fromString(nodeId);
            this.tenantId = tenantId;
            this.projectId = projectId;
        }

        NodeRecord record() {
            return new NodeRecord(nodeId, tenantId, projectId, "collect", "采集节点", "1.0.0", null, null,
                    Instant.now(), null, 0, null);
        }

        void connect() {
            sessions.register(new NodeSession(nodeId.toString(), "collect", "1.0.0", "cma.node.v1", Instant.now()),
                    () -> { }, message -> {
                        if (message.hasCollectTask()) {
                            receivedTasks.add(message.getCollectTask());
                            return true;
                        }
                        CredentialResponse response = credentialResponse(message);
                        if (response == null) {
                            return true;
                        }
                        NodeMessage reply = NodeMessage.newBuilder().setCredentialResponse(response).build();
                        TenantContext.runAs(tenantId.toString(), nodeId.toString(),
                                () -> nodeRegistry.accept(record(), reply));
                        return true;
                    });
        }

        private CredentialResponse credentialResponse(ConsoleMessage message) {
            if (message.hasCredentialStoreRequest()) {
                CredentialStoreRequest request = message.getCredentialStoreRequest();
                return CredentialResponse.newBuilder().setRequestId(request.getRequestId())
                        .setAlias(request.getAlias()).setAction("store").setOk(true).build();
            }
            if (message.hasCredentialDeleteRequest()) {
                CredentialDeleteRequest request = message.getCredentialDeleteRequest();
                return CredentialResponse.newBuilder().setRequestId(request.getRequestId())
                        .setAlias(request.getAlias()).setAction("delete").setOk(true).build();
            }
            return null;
        }
    }

    private void sendHost(FakeNode node, long seq, String ip, String hostname, String source, String payload) {
        HostRecord record = HostRecord.newBuilder().setIp(ip).setHostname(hostname).setSource(source)
                .setPayloadJson(ByteString.copyFromUtf8(payload)).setCollectedAt(Instant.now().getEpochSecond())
                .build();
        NodeMessage msg = NodeMessage.newBuilder().setSeq(seq)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(record)).build();
        assertTrue(TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), msg)));
    }

    private Map<String, Object> hostRow(UUID tenantId, UUID projectId, String ip) {
        return TenantContext.callAs(tenantId.toString(), null, () -> jdbc.queryForMap(
                "select hostname, flags, agent_fallback, permission_incomplete, permission_gap_reason"
                        + " from host where project_id = ? and ip = ?::inet", projectId, ip));
    }

    @Test
    void sudoersDownloadPermissionsAndContent() throws Exception {
        Account manager = account("perm-sudoers");
        String projectId = createProject(manager, "sudoers 下载项目");
        Account engineer = member(manager, projectId, "ENGINEER", "perm-sudoers-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "perm-sudoers-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "perm-sudoers-customer");
        Account outsider = account("perm-sudoers-outsider");
        String path = "/api/v1/projects/" + projectId + "/hosts/sudoers";

        ResponseEntity<String> ok = getText(path, engineer.token());
        assertEquals(HttpStatus.OK, ok.getStatusCode(), ok.getBody());
        String body = ok.getBody();
        assertTrue(body.contains("Cmnd_Alias CMA_READONLY"));
        for (String cmd : List.of("ss -tunap", "netstat -tunap", "lsof -i -n -P", "cat /proc/*/cmdline")) {
            assertTrue(body.contains(cmd), "missing command: " + cmd);
        }
        assertTrue(body.contains("NOPASSWD: CMA_READONLY"));
        assertTrue(body.contains("/usr/sbin/ss -tunap"));
        assertTrue(body.contains("/usr/bin/ss -tunap"));
        assertFalse(body.contains("/bin/sh"));
        assertFalse(body.contains("/bin/bash"));
        assertFalse(body.contains("ALL=ALL"));
        assertTrue(ok.getHeaders().getContentDisposition().getFilename().contains("cma-readonly.sudoers"));

        assertEquals(HttpStatus.OK, getText(path, architect.token()).getStatusCode());
        ResponseEntity<String> customerDenied = getText(path, customer.token());
        assertEquals(HttpStatus.FORBIDDEN, customerDenied.getStatusCode());
        assertTrue(customerDenied.getBody() != null && customerDenied.getBody().contains("40303"),
                String.valueOf(customerDenied.getBody()));
        ResponseEntity<String> outsiderDenied = getText(path, outsider.token());
        assertEquals(HttpStatus.FORBIDDEN, outsiderDenied.getStatusCode());
        assertTrue(outsiderDenied.getBody() != null && outsiderDenied.getBody().contains("40301"),
                String.valueOf(outsiderDenied.getBody()));
        ResponseEntity<String> anonymousDenied = getText(path, null);
        assertEquals(HttpStatus.UNAUTHORIZED, anonymousDenied.getStatusCode());

        // 归档项目只读可访问
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(HttpStatus.OK, getText(path, engineer.token()).getStatusCode());
    }

    @Test
    void sshGapsMarkAndRecollectClearsFlagAndCoexistsWithAgentFallback() throws Exception {
        Account manager = account("perm-gap");
        String projectId = createProject(manager, "权限不足补全项目");
        Account engineer = member(manager, projectId, "ENGINEER", "perm-gap-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID tenant = manager.tenantId();
        UUID project = UUID.fromString(projectId);

        // 1) 非 root 只读账号采集出现权限 gap → 标记「依赖不完整」
        sendHost(node, 1, "10.0.0.9", "app-1", "ssh",
                "{\"gaps\":[{\"item\":\"network_process\",\"reason\":\"sudo unavailable or permission denied\"}]}");
        Map<String, Object> row = hostRow(tenant, project, "10.0.0.9");
        assertTrue(String.valueOf(row.get("flags")).contains("依赖不完整"));
        assertEquals(true, row.get("permission_incomplete"));
        assertTrue(String.valueOf(row.get("permission_gap_reason")).contains("network_process"));

        // 2) 授权 sudo 后重采（无权限 gap）→ 清除权限不足标记
        sendHost(node, 2, "10.0.0.9", "app-1", "ssh", "{\"gaps\":[]}");
        row = hostRow(tenant, project, "10.0.0.9");
        assertFalse(String.valueOf(row.get("flags")).contains("依赖不完整"));
        assertEquals(false, row.get("permission_incomplete"));
        assertNull(row.get("permission_gap_reason"));

        // 3) Agent 无 eBPF 回退也打「依赖不完整」
        sendHost(node, 3, "10.0.0.9", "app-1", "agent",
                "{\"system\":{\"hostname\":\"app-1\"},\"agent_capabilities\":{\"mode\":\"poll\",\"fallback\":true,"
                        + "\"fallback_reason\":\"kernel 3.10 < 4.18\"}}");
        row = hostRow(tenant, project, "10.0.0.9");
        assertTrue(String.valueOf(row.get("flags")).contains("依赖不完整"));
        assertEquals(true, row.get("agent_fallback"));

        // 4) 同时存在权限不足：SSH 授权重采成功只清 permission_incomplete，不摘掉标记（agent_fallback 仍在）
        sendHost(node, 4, "10.0.0.9", "app-1", "ssh",
                "{\"gaps\":[{\"item\":\"process_cmdline\",\"reason\":\"permission denied\"}]}");
        row = hostRow(tenant, project, "10.0.0.9");
        assertEquals(true, row.get("permission_incomplete"));
        sendHost(node, 5, "10.0.0.9", "app-1", "ssh", "{\"system\":{\"hostname\":\"app-1\"}}");
        row = hostRow(tenant, project, "10.0.0.9");
        assertEquals(false, row.get("permission_incomplete"));
        assertTrue(String.valueOf(row.get("flags")).contains("依赖不完整"));
        assertEquals(true, row.get("agent_fallback"));

        // 5) 部署具备完整 eBPF 能力的 Agent（fallback=false）→ 两种原因均消除后移除标记
        sendHost(node, 6, "10.0.0.9", "app-1", "agent",
                "{\"system\":{\"hostname\":\"app-1\"},\"agent_capabilities\":{\"mode\":\"ebpf+poll\",\"fallback\":false}}");
        row = hostRow(tenant, project, "10.0.0.9");
        assertEquals(false, row.get("agent_fallback"));
        assertEquals(false, row.get("permission_incomplete"));
        assertFalse(String.valueOf(row.get("flags")).contains("依赖不完整"));
    }
}
