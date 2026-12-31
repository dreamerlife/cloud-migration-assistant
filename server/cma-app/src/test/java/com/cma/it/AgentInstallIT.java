package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.common.TokenDigests;
import com.cma.node.v1.AgentEnrollRequest;
import com.cma.node.v1.AgentEnrollResponse;
import com.cma.node.v1.AgentControlResult;
import com.cma.node.v1.AgentInstallBatch;
import com.cma.node.v1.AgentInstallReport;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialDeleteRequest;
import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.CredentialStoreRequest;
import com.cma.node.v1.HostBatch;
import com.cma.node.v1.HostFailure;
import com.cma.node.v1.HostRecord;
import com.cma.node.v1.MetricBatch;
import com.cma.node.v1.MetricPoint;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.TaskEvent;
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
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-02 Agent 安装（D-03、ADR-10）：7 天安装令牌只存摘要、权限与归档只读、跨项目隔离、
 * 批量下发跳过 3.2.2 不支持系统改走无代理并计数、节点安装结果回传后能力回退标记「依赖不完整」
 * 以及运行时跳过目标自动创建无代理回退任务。
 */
class AgentInstallIT extends IntegrationTestBase {

    @Test
    void publicAgentCaCarriesDigestOfActualBody() {
        ResponseEntity<String> ca = rest.getForEntity("/api/v1/public/agents/ca.crt", String.class);
        assertEquals(HttpStatus.OK, ca.getStatusCode());
        assertTrue(ca.getBody().contains("BEGIN CERTIFICATE"));
        assertEquals(TokenDigests.sha256Hex(ca.getBody()), ca.getHeaders().getFirst("X-Content-SHA256"));
    }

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

    private final class FakeNode {
        final UUID nodeId;
        final UUID tenantId;
        final UUID projectId;
        final List<CollectTask> receivedTasks = new CopyOnWriteArrayList<>();
        final List<AgentEnrollResponse> enrollResponses = new CopyOnWriteArrayList<>();
        final List<com.cma.node.v1.AgentControlRequest> receivedControls = new CopyOnWriteArrayList<>();

        FakeNode(UUID tenantId, UUID projectId, String nodeId) {
            this.nodeId = UUID.fromString(nodeId);
            this.tenantId = tenantId;
            this.projectId = projectId;
        }

        NodeRecord record() {
            return new NodeRecord(nodeId, tenantId, projectId, "collect", "采集节点-1", "1.0.0", null, null,
                    Instant.now(), null, 0, null);
        }

        void connect() {
            sessions.register(new NodeSession(nodeId.toString(), "collect", "1.0.0", "cma.node.v1", Instant.now()),
                    () -> { }, message -> {
                        if (message.hasCollectTask()) {
                            receivedTasks.add(message.getCollectTask());
                            return true;
                        }
                        if (message.hasAgentEnrollResponse()) {
                            enrollResponses.add(message.getAgentEnrollResponse());
                            return true;
                        }
                        if (message.hasAgentControlRequest()) {
                            receivedControls.add(message.getAgentControlRequest());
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

    private void saveCredential(String projectId, Account engineer, String nodeId, String alias) {
        saveCredential(projectId, engineer, nodeId, alias, false);
    }

    private void saveCredential(String projectId, Account engineer, String nodeId, String alias, boolean autoDelete) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alias", alias);
        body.put("nodeId", nodeId);
        body.put("type", "ssh_key");
        body.put("username", "root");
        body.put("secret", "-----BEGIN OPENSSH PRIVATE KEY-----");
        body.put("autoDelete", autoDelete);
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/credentials",
                engineer.token(), body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
    }

    private void seedHost(UUID tenantId, String projectId, String ip, String hostname, String osName,
                          String osVersion, boolean fallback) {
        TenantContext.runAs(tenantId.toString(), null, () -> jdbc.update(
                "insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version,"
                        + " agent_fallback) values (?, ?, ?, ?::inet, ?, ?, ?, ?)",
                UUID.randomUUID(), tenantId, UUID.fromString(projectId), ip, hostname, osName, osVersion, fallback));
    }

    private Map<String, Object> deployBody(String nodeId, String alias, List<String> targets) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nodeId", nodeId);
        body.put("method", "ssh");
        body.put("targets", targets);
        body.put("credentialAlias", alias);
        body.put("concurrency", 20);
        body.put("fallbackToAgentless", true);
        return body;
    }

    @Test
    void installTokenStoresOnlyDigestEnforcesPermissionsAndArchivedReadOnly() throws Exception {
        Account manager = account("agent-token");
        String projectId = createProject(manager, "Agent 安装令牌项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-token-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "agent-token-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "agent-token-customer");
        Account outsider = account("agent-token-outsider");
        String nodeId = registerNode(projectId, engineer, "collect");

        String path = "/api/v1/projects/" + projectId + "/agents/install-tokens";
        ResponseEntity<JsonNode> info = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/agents/install-info", engineer.token(), null);
        assertEquals(HttpStatus.OK, info.getStatusCode(), String.valueOf(info.getBody()));
        assertTrue(info.getBody().path("data").has("serverAddr"));
        assertTrue(info.getBody().path("data").has("consoleUrl"));
        assertTrue(info.getBody().path("data").has("insecure"));

        Map<String, Object> body = Map.of("nodeId", nodeId, "maxUses", 50,
                "serverAddr", "172.31.39.182:8443",
                "consoleUrl", "https://console.example.com",
                "insecure", true);
        ResponseEntity<JsonNode> created = call(HttpMethod.POST, path, engineer.token(), body);
        assertEquals(HttpStatus.OK, created.getStatusCode(), String.valueOf(created.getBody()));
        JsonNode data = created.getBody().path("data");
        String token = data.path("token").asText();
        assertFalse(token.isBlank());
        assertEquals(50, data.path("maxUses").asInt());
        Instant expiresAt = Instant.parse(data.path("expiresAt").asText());
        assertTrue(expiresAt.isAfter(Instant.now().plus(Duration.ofDays(6)).minusSeconds(60)));
        assertTrue(expiresAt.isBefore(Instant.now().plus(Duration.ofDays(7)).plusSeconds(60)));
        String installCommand = data.path("installCommand").asText();
        assertTrue(installCommand.startsWith(
                "curl -fsSL -k https://console.example.com/api/v1/public/agents/install.sh | sudo bash -s --"));
        assertTrue(installCommand.contains("--token " + token));
        assertTrue(installCommand.contains("--server 172.31.39.182:8443"));
        assertTrue(installCommand.contains("--console https://console.example.com"));
        assertTrue(installCommand.endsWith("--insecure"));
        String installCommandWindows = data.path("installCommandWindows").asText();
        assertTrue(installCommandWindows.startsWith(
                "& { "));
        assertTrue(installCommandWindows.contains(
                "https://console.example.com/api/v1/public/agents/install.ps1"));
        assertTrue(installCommandWindows.contains("-Token '" + token + "'"));
        assertTrue(installCommandWindows.contains("-Server '172.31.39.182:8443'"));
        assertTrue(installCommandWindows.contains("-Console 'https://console.example.com'"));
        assertFalse(installCommandWindows.contains("-Insecure"));
        assertTrue(installCommandWindows.contains("X-Content-SHA256"));

        String storedHash = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select token_hash from agent_install_token where id = ?",
                String.class, UUID.fromString(data.path("id").asText())));
        assertEquals(TokenDigests.sha256Hex(token), storedHash);
        assertNotEquals(token, storedHash);
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'AGENT_INSTALL_TOKEN'",
                UUID.fromString(projectId)));

        // 权限：仅交付工程师（TASK）
        for (Account denied : List.of(manager, architect, customer, outsider)) {
            assertEquals(40301, call(HttpMethod.POST, path, denied.token(), body).getBody().path("code").asInt());
        }
        assertEquals(40101, call(HttpMethod.POST, path, null, body).getBody().path("code").asInt());

        // 参数校验：maxUses 范围与未提供/未配置的地址均返回 40001
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(), Map.of("maxUses", 0))
                .getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(), Map.of("maxUses", 1))
                .getBody().path("code").asInt());

        // 跨项目不可用（其他项目成员调用返回 40301）
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "agent-token-other");
        assertEquals(40301, call(HttpMethod.POST, path, otherEngineer.token(), body)
                .getBody().path("code").asInt());

        // 归档项目写操作 40302
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(40302, call(HttpMethod.POST, path, engineer.token(), body).getBody().path("code").asInt());
    }

    @Test
    void deploySkipsUnsupportedSystemsAndInstallReportMarksFallbackAndCreatesAgentlessTask() throws Exception {
        Account manager = account("agent-deploy");
        String projectId = createProject(manager, "Agent 批量下发项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-deploy-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "ssh-main");
        saveCredential(projectId, engineer, nodeId, "ssh-temp", true);

        seedHost(manager.tenantId(), projectId, "10.0.1.1", "centos6", "CentOS", "6.10", false);
        seedHost(manager.tenantId(), projectId, "10.0.1.2", "win2008", "Windows Server 2008 R2", "6.1", false);
        seedHost(manager.tenantId(), projectId, "10.0.1.3", "centos7", "CentOS", "7.9", true);
        seedHost(manager.tenantId(), projectId, "10.0.1.4", "ubuntu22", "Ubuntu", "22.04", false);

        String deployPath = "/api/v1/projects/" + projectId + "/agents/deploy";
        ResponseEntity<JsonNode> rejected = call(HttpMethod.POST, deployPath, engineer.token(),
                deployBody(nodeId, "ssh-temp", List.of("10.0.1.4")));
        assertEquals(HttpStatus.BAD_REQUEST, rejected.getStatusCode(), String.valueOf(rejected.getBody()));
        assertEquals(40001, rejected.getBody().path("code").asInt());
        assertTrue(node.receivedTasks.isEmpty(), "自动删除型凭据应在下发前被拒绝");
        ResponseEntity<JsonNode> deployed = call(HttpMethod.POST, deployPath, engineer.token(),
                deployBody(nodeId, "ssh-main", List.of("10.0.1.1", "10.0.1.2", "10.0.1.3", "10.0.1.4")));
        assertEquals(HttpStatus.OK, deployed.getStatusCode(), String.valueOf(deployed.getBody()));
        JsonNode data = deployed.getBody().path("data");
        String deployTaskId = data.path("deployTaskId").asText();
        String agentlessTaskId = data.path("agentlessTaskId").asText();
        assertFalse(deployTaskId.isBlank());
        assertFalse(agentlessTaskId.isBlank());
        assertEquals(List.of("10.0.1.3", "10.0.1.4"), textList(data.path("supportedTargets")));
        assertEquals(2, data.path("unsupportedSkippedCount").asInt());
        assertEquals(2, data.path("agentlessFallbackCount").asInt());
        assertEquals(1, data.path("ebpfFallbackCount").asInt());
        assertEquals(2, node.receivedTasks.size(), "应分别下发 Agent 安装任务与无代理回退任务");
        CollectTask agentTask = node.receivedTasks.get(0);
        assertEquals("agent", agentTask.getMethod());
        assertEquals(List.of("10.0.1.3", "10.0.1.4"), agentTask.getTargetsList());
        assertEquals(List.of("agent_install", "capabilities_probe"), agentTask.getItemsList());
        String installToken = agentTask.getInstallToken();
        assertEquals(43, installToken.length());
        CollectTask fallbackTask = node.receivedTasks.get(1);
        assertEquals("ssh", fallbackTask.getMethod());
        assertEquals(List.of("10.0.1.1", "10.0.1.2"), fallbackTask.getTargetsList());
        assertEquals("", fallbackTask.getInstallToken());

        String storedHash = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select token_hash from agent_install_token where project_id = ? and max_uses = 2",
                String.class, UUID.fromString(projectId)));
        assertEquals(TokenDigests.sha256Hex(installToken), storedHash);
        assertEquals(2, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("collect_task", "project_id = ?", UUID.fromString(projectId))));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'AGENT_DEPLOY'",
                UUID.fromString(projectId)));

        // 节点上报安装结果：能力回退标记「依赖不完整」，运行时跳过目标自动创建无代理回退任务
        NodeMessage report = NodeMessage.newBuilder().setSeq(1)
                .setAgentInstallBatch(AgentInstallBatch.newBuilder()
                        .addItems(AgentInstallReport.newBuilder()
                                .setTaskId(deployTaskId).setTarget("10.0.1.4").setAction("installed")
                                .setOsName("Ubuntu").setOsVersion("22.04").setArch("x86_64")
                                .setMode("poll").setFallback(true).setFallbackReason("kernel 4.15 < 4.18"))
                        .addItems(AgentInstallReport.newBuilder()
                                .setTaskId(deployTaskId).setTarget("10.0.1.5").setAction("skipped_agentless")
                                .setReason("PRD 3.2.2 不支持 CentOS 6.10")
                                .setOsName("CentOS").setOsVersion("6.10").setArch("x86_64")))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), report)));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select agent_mode, agent_fallback, agent_fallback_reason, flags"
                        + " from host where project_id = ? and ip = '10.0.1.4'::inet", UUID.fromString(projectId)));
        assertEquals("poll", host.get("agent_mode"));
        assertEquals(true, host.get("agent_fallback"));
        assertEquals("kernel 4.15 < 4.18", host.get("agent_fallback_reason"));
        assertTrue(String.valueOf(host.get("flags")).contains("依赖不完整"));

        assertEquals(3, node.receivedTasks.size(), "运行时跳过目标应自动创建无代理回退任务");
        CollectTask runtimeFallback = node.receivedTasks.get(2);
        assertEquals("ssh", runtimeFallback.getMethod());
        assertEquals(List.of("10.0.1.5"), runtimeFallback.getTargetsList());
        assertEquals("ssh-main", runtimeFallback.getCredentialAlias());
        assertEquals(3, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("collect_task", "project_id = ?", UUID.fromString(projectId))));
        assertEquals(2, countRows("audit_log", "project_id = ? and action = 'AGENT_DEPLOY'",
                UUID.fromString(projectId)));

        // 重复序号幂等：同一批上报不会重复创建回退任务
        assertFalse(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), report)));
        assertEquals(3, node.receivedTasks.size());

        // 收到 Agent 主机上报后才能定向下发控制指令。
        sendAgentHost(node, 2, "10.0.1.4", "ubuntu22");
        UUID hostId = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select id from host where project_id = ? and ip = '10.0.1.4'::inet",
                UUID.class, UUID.fromString(projectId)));
        String controlPath = "/api/v1/projects/" + projectId + "/agents/control";
        ResponseEntity<JsonNode> controlled = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId.toString(), "action", "uninstall"));
        assertEquals(HttpStatus.OK, controlled.getStatusCode(), String.valueOf(controlled.getBody()));
        assertEquals("10.0.1.4", controlled.getBody().path("data").path("hostIp").asText());
        assertEquals("uninstall", controlled.getBody().path("data").path("action").asText());
        // 下发成功仅记录为 issued（待 Agent 确认），不直接视为执行成功。
        assertEquals("issued", controlled.getBody().path("data").path("status").asText());
        String controlId = controlled.getBody().path("data").path("controlId").asText();
        assertFalse(controlId.isBlank());
        assertFalse(controlled.getBody().path("data").path("expiresAt").asText().isBlank());
        assertEquals(1, node.receivedControls.size());
        assertEquals("10.0.1.4", node.receivedControls.get(0).getHostIp());
        assertEquals("uninstall", node.receivedControls.get(0).getAction());
        assertEquals(controlId, node.receivedControls.get(0).getControlId());
        assertEquals(1, countRows("agent_control_request", "project_id = ? and id = ? and status = 'issued'",
                UUID.fromString(projectId), UUID.fromString(controlId)));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'AGENT_CONTROL'",
                UUID.fromString(projectId)));
        ResponseEntity<JsonNode> controlStatus = call(HttpMethod.GET, controlPath + "/" + controlId,
                engineer.token(), null);
        assertEquals(HttpStatus.OK, controlStatus.getStatusCode(), String.valueOf(controlStatus.getBody()));
        assertEquals("issued", controlStatus.getBody().path("data").path("status").asText());

        // Agent 经采集节点回传执行结果：状态更新为 completed，重复/错误主机的回执不覆盖。
        NodeMessage controlResult = NodeMessage.newBuilder().setSeq(99)
                .setAgentControlResult(AgentControlResult.newBuilder()
                        .setControlId(controlId).setInstanceId("inst-1").setAction("uninstall")
                        .setOk(true).setHostIp("10.0.1.4").setExecutedAt(java.time.Instant.now().getEpochSecond()))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), controlResult)));
        assertEquals("completed", call(HttpMethod.GET, controlPath + "/" + controlId, engineer.token(), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1, countRows("agent_control_request", "project_id = ? and status = 'completed'",
                UUID.fromString(projectId)));
        NodeMessage wrongHostResult = NodeMessage.newBuilder().setSeq(100)
                .setAgentControlResult(AgentControlResult.newBuilder()
                        .setControlId(controlId).setAction("uninstall").setOk(false).setError("failed")
                        .setHostIp("10.0.1.99").setExecutedAt(java.time.Instant.now().getEpochSecond()))
                .build();
        TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), wrongHostResult));
        assertEquals("completed", call(HttpMethod.GET, controlPath + "/" + controlId, engineer.token(), null)
                .getBody().path("data").path("status").asText());

        // 已卸载主机再次控制返回明确错误，不再下发给采集节点。
        ResponseEntity<JsonNode> afterUninstall = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId.toString(), "action", "stop"));
        assertEquals(HttpStatus.CONFLICT, afterUninstall.getStatusCode(), String.valueOf(afterUninstall.getBody()));
        assertEquals(40901, afterUninstall.getBody().path("code").asInt());

        // 另一台未卸载主机：节点拒单显式回执（ok=false）记录 failed 与产品级失败原因，而非一直等待过期。
        seedHost(manager.tenantId(), projectId, "10.0.1.5", "ubuntu23", "Ubuntu", "22.04", false);
        sendAgentHost(node, 101, "10.0.1.5", "ubuntu23");
        UUID otherHostId = TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForObject(
                        "select id from host where project_id = ? and ip = '10.0.1.5'::inet", UUID.class,
                        UUID.fromString(projectId)));
        ResponseEntity<JsonNode> rejectedControl = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", otherHostId.toString(), "action", "stop"));
        assertEquals(HttpStatus.OK, rejectedControl.getStatusCode(), String.valueOf(rejectedControl.getBody()));
        String rejectedId = rejectedControl.getBody().path("data").path("controlId").asText();
        NodeMessage rejection = NodeMessage.newBuilder().setSeq(102)
                .setAgentControlResult(AgentControlResult.newBuilder()
                        .setControlId(rejectedId).setAction("stop").setOk(false).setError("目标主机没有在线的 Agent 实例")
                        .setHostIp("10.0.1.5").setExecutedAt(java.time.Instant.now().getEpochSecond()))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), rejection)));
        JsonNode rejectedStatus = call(HttpMethod.GET, controlPath + "/" + rejectedId, engineer.token(), null)
                .getBody().path("data");
        assertEquals("failed", rejectedStatus.path("status").asText());
        assertEquals("目标主机没有在线的 Agent 实例", rejectedStatus.path("error").asText());

        assertEquals(40401, call(HttpMethod.GET, controlPath + "/" + UUID.randomUUID(), engineer.token(), null)
                .getBody().path("code").asInt());

        assertEquals(40001, call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId.toString(), "action", "reboot")).getBody().path("code").asInt());
    }

    @Test
    void agentInstallReportDoesNotBreakStreamWhenFallbackCreationConflicts() throws Exception {
        Account manager = account("agent-stream");
        String projectId = createProject(manager, "Agent 回退冲突项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-stream-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "ssh-main");

        String deployPath = "/api/v1/projects/" + projectId + "/agents/deploy";
        ResponseEntity<JsonNode> deployed = call(HttpMethod.POST, deployPath, engineer.token(),
                deployBody(nodeId, "ssh-main", List.of("10.0.1.9")));
        assertEquals(HttpStatus.OK, deployed.getStatusCode(), String.valueOf(deployed.getBody()));
        String deployTaskId = deployed.getBody().path("data").path("deployTaskId").asText();
        assertFalse(deployTaskId.isBlank());

        // 模拟历史数据：凭据在任务创建后被改为自动删除型，上报跳过目标时回退任务创建冲突
        UUID projectUuid = UUID.fromString(projectId);
        TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.update(
                "update credential set auto_delete = true where project_id = ? and alias = 'ssh-main'", projectUuid));
        NodeMessage skipped = NodeMessage.newBuilder().setSeq(1)
                .setAgentInstallBatch(AgentInstallBatch.newBuilder()
                        .addItems(AgentInstallReport.newBuilder()
                                .setTaskId(deployTaskId).setTarget("10.0.1.9").setAction("skipped_agentless")
                                .setReason("PRD 3.2.2 不支持 CentOS 6.10")
                                .setOsName("CentOS").setOsVersion("6.10").setArch("x86_64")))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), skipped)));
        assertEquals(1, node.receivedTasks.size(), "回退任务创建失败时不额外下发任务");
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'AGENT_DEPLOY'"
                + " and detail->>'result' = 'failed'", projectUuid));

        // 同一上传队列后续的进度事件仍可正常接收
        NodeMessage progress = NodeMessage.newBuilder().setSeq(2)
                .setTaskEvent(TaskEvent.newBuilder()
                        .setTaskId(deployTaskId).setStatus("running").setPercent(50))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), progress)));
        assertEquals("running", call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/collect-tasks/"
                + deployTaskId, engineer.token(), null).getBody().path("data").path("status").asText());

        // 失败主机重试：为 method=agent 的重试任务重新签发安装令牌并下发
        NodeMessage failed = NodeMessage.newBuilder().setSeq(3)
                .setTaskEvent(TaskEvent.newBuilder().setTaskId(deployTaskId).setStatus("failed").setPercent(100)
                        .addFailures(HostFailure.newBuilder().setTarget("10.0.1.9")
                                .setReason("connect_timeout").setDetail("timeout")))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), failed)));
        String retryPath = "/api/v1/projects/" + projectId + "/collect-tasks/" + deployTaskId + "/retry";
        // 回退冲突后原凭据仍为自动删除型，重试也不能绕过安装凭据约束。
        assertEquals(40001, call(HttpMethod.POST, retryPath, engineer.token(), null).getBody().path("code").asInt());
        assertEquals(1, node.receivedTasks.size());
        saveCredential(projectId, engineer, nodeId, "ssh-retry");
        ResponseEntity<JsonNode> retried = call(HttpMethod.POST, retryPath, engineer.token(),
                Map.of("targets", List.of("10.0.1.9"), "credentialAlias", "ssh-retry"));
        assertEquals(HttpStatus.OK, retried.getStatusCode(), String.valueOf(retried.getBody()));
        JsonNode retryData = retried.getBody().path("data");
        assertEquals("agent", retryData.path("method").asText());
        assertEquals("ssh-retry", retryData.path("options").path("credentialAlias").asText());
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'COLLECT_TASK_RETRY'"
                + " and detail->>'credentialChanged' = 'true'", projectUuid));
        assertEquals(deployTaskId, retryData.path("retryOf").asText());
        assertEquals(List.of("10.0.1.9"), textList(retryData.path("targets")));
        assertEquals(2, node.receivedTasks.size());
        assertNotEquals(node.receivedTasks.get(0).getInstallToken(),
                node.receivedTasks.get(1).getInstallToken());
        assertEquals(43, node.receivedTasks.get(1).getInstallToken().length());
    }

    @Test
    void agentEnrollExchangesTokenForCertificateAndRejectsInvalidTokens() throws Exception {
        Account manager = account("agent-enroll");
        String projectId = createProject(manager, "Agent 换证项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-enroll-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();

        String tokensPath = "/api/v1/projects/" + projectId + "/agents/install-tokens";
        ResponseEntity<JsonNode> created = call(HttpMethod.POST, tokensPath, engineer.token(),
                Map.of("nodeId", nodeId, "maxUses", 1, "serverAddr", "10.0.1.10:8443",
                        "consoleUrl", "https://console.example.com"));
        assertEquals(HttpStatus.OK, created.getStatusCode(), String.valueOf(created.getBody()));
        String token = created.getBody().path("data").path("token").asText();
        String tokenId = created.getBody().path("data").path("id").asText();
        String csrPem = csr();

        AgentEnrollResponse resp = sendEnroll(node, "req-1", token, csrPem, "10.0.1.4");
        assertTrue(resp.getOk(), resp.getError());
        assertEquals("req-1", resp.getRequestId());
        X509Certificate cert = parseCertificate(resp.getCertificatePem());
        assertEquals("CN=agent:10.0.1.4", cert.getSubjectX500Principal().getName());
        assertTrue(cert.getNotAfter().toInstant().isAfter(Instant.now()));
        assertFalse(resp.getCaCertificatePem().isBlank());
        assertTrue(resp.getExpiresAt() > Instant.now().getEpochSecond());
        Integer used = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select used_count from agent_install_token where id = ?", Integer.class, UUID.fromString(tokenId)));
        assertEquals(1, used);

        // 单次令牌再次使用被拒绝
        resp = sendEnroll(node, "req-2", token, csrPem, "10.0.1.4");
        assertFalse(resp.getOk());
        assertTrue(resp.getError().contains("无效"));

        // 未知令牌被拒绝
        resp = sendEnroll(node, "req-3", "not-a-valid-token", csrPem, "10.0.1.4");
        assertFalse(resp.getOk());

        // 非法 host_ip 被拒绝
        resp = sendEnroll(node, "req-4", token, csrPem, "10.0.1.4;rm -rf");
        assertFalse(resp.getOk());

        // 过期令牌被拒绝
        ResponseEntity<JsonNode> second = call(HttpMethod.POST, tokensPath, engineer.token(),
                Map.of("nodeId", nodeId, "maxUses", 1, "serverAddr", "10.0.1.10:8443",
                        "consoleUrl", "https://console.example.com"));
        String expiredToken = second.getBody().path("data").path("token").asText();
        String expiredId = second.getBody().path("data").path("id").asText();
        TenantContext.runAs(manager.tenantId().toString(), null, () -> jdbc.update(
                "update agent_install_token set expires_at = now() - interval '1 hour' where id = ?",
                UUID.fromString(expiredId)));
        resp = sendEnroll(node, "req-5", expiredToken, csrPem, "10.0.1.4");
        assertFalse(resp.getOk());

        // 其他项目的令牌不能在本项目使用
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "agent-enroll-other");
        ResponseEntity<JsonNode> otherToken = call(HttpMethod.POST,
                "/api/v1/projects/" + otherProjectId + "/agents/install-tokens", otherEngineer.token(),
                Map.of("maxUses", 1, "serverAddr", "10.0.1.10:8443",
                        "consoleUrl", "https://console.example.com"));
        resp = sendEnroll(node, "req-6", otherToken.getBody().path("data").path("token").asText(), csrPem, "10.0.1.4");
        assertFalse(resp.getOk());
    }

    private AgentEnrollResponse sendEnroll(FakeNode node, String requestId, String token, String csrPem,
                                           String hostIp) {
        NodeMessage message = NodeMessage.newBuilder().setAgentEnrollRequest(AgentEnrollRequest.newBuilder()
                .setRequestId(requestId).setToken(token).setCsrPem(csrPem).setHostIp(hostIp)).build();
        int before = node.enrollResponses.size();
        assertTrue(TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), message)));
        assertEquals(before + 1, node.enrollResponses.size());
        return node.enrollResponses.get(node.enrollResponses.size() - 1);
    }

    private static X509Certificate parseCertificate(String pem) throws Exception {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        return (X509Certificate) factory.generateCertificate(
                new ByteArrayInputStream(pem.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private int countRows(String table, String where, Object... args) {
        Integer count = jdbc.queryForObject("select count(*) from " + table + " where " + where, Integer.class, args);
        return count == null ? 0 : count;
    }

    private static List<String> textList(JsonNode array) {
        return java.util.stream.StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }

    private void sendAgentHost(FakeNode node, long seq, String ip, String hostname) {
        HostRecord record = HostRecord.newBuilder().setIp(ip).setHostname(hostname).setSource("agent")
                .setPayloadJson(ByteString.copyFromUtf8("{\"system\":{\"hostname\":\"" + hostname
                        + "\"},\"agent_capabilities\":{\"mode\":\"poll\",\"fallback\":true,"
                        + "\"fallback_reason\":\"windows_no_ebpf\"}}"))
                .setCollectedAt(Instant.now().getEpochSecond()).build();
        NodeMessage message = NodeMessage.newBuilder().setSeq(seq)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(record)).build();
        assertTrue(TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), message)));
    }

    private void acceptControlResult(FakeNode node, long seq, String controlId, String action, String hostIp,
                                     boolean ok, String error) {
        NodeMessage message = NodeMessage.newBuilder().setSeq(seq)
                .setAgentControlResult(AgentControlResult.newBuilder().setControlId(controlId).setAction(action)
                        .setOk(ok).setError(error == null ? "" : error).setHostIp(hostIp)
                        .setExecutedAt(Instant.now().getEpochSecond()))
                .build();
        assertTrue(TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), message)));
    }

    private Map<String, Object> hostAgentRow(UUID tenantId, UUID projectId, String ip) {
        return TenantContext.callAs(tenantId.toString(), null, () -> jdbc.queryForMap(
                "select id, sources::text as sources, agent_status, agent_last_seen_at, agent_control_at, hostname"
                        + " from host where project_id = ? and ip = ?::inet", projectId, ip));
    }

    @Test
    void agentReportViaPublicIpMergesIntoCloudHostAndTracksStatus() throws Exception {
        Account manager = account("agent-public-ip");
        String projectId = createProject(manager, "Agent 公网合并项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-public-ip-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID tenant = manager.tenantId();
        UUID project = UUID.fromString(projectId);

        // 云同步主机：私网 IP 身份 + 云侧公网地址
        seedHost(tenant, projectId, "10.0.2.10", "ecs-cloud", "CentOS", "7.9", false);
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "update host set sources = '{cloud_api}', public_ips = '{47.2.3.4}'::inet[]"
                        + " where project_id = ? and ip = '10.0.2.10'::inet", project));

        // Agent 以公网 IP 上报 → 合并到同一主机，状态落在私网 IP 主机上
        sendAgentHost(node, 1, "47.2.3.4", "ecs-cloud");
        assertEquals(1, countRows("host", "project_id = ?", project));
        Map<String, Object> host = hostAgentRow(tenant, project, "10.0.2.10");
        assertEquals("installed", host.get("agent_status"));
        assertTrue(String.valueOf(host.get("sources")).contains("agent"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));
        JsonNode summary = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/hosts?keyword=10.0.2.10",
                engineer.token(), null).getBody().path("data").path("items").get(0);
        assertEquals(List.of("47.2.3.4"), textList(summary.path("publicIps")));

        String controlPath = "/api/v1/projects/" + projectId + "/agents/control";
        // 模拟升级时已经安装、尚无控制路由的主机，只有近期性能点到达。
        TenantContext.runAs(tenant.toString(), null, () -> jdbc.update(
                "update host set agent_node_id = null, agent_host_ip = null, agent_reported_at = null"
                        + " where project_id = ? and id = ?", project, host.get("id")));
        NodeMessage metrics = NodeMessage.newBuilder().setSeq(2).setMetricBatch(MetricBatch.newBuilder()
                .addPoints(MetricPoint.newBuilder().setHostIp("47.2.3.4").setMetric("cpu").setSource("agent")
                        .setTs(Instant.now().minusSeconds(90).getEpochSecond()).setAvg(10).setMax(20))).build();
        assertTrue(TenantContext.callAs(tenant.toString(), nodeId, () -> nodeRegistry.accept(node.record(), metrics)));
        assertEquals(host.get("agent_last_seen_at"), hostAgentRow(tenant, project, "10.0.2.10").get("agent_last_seen_at"));
        long seq = 3;
        for (String action : List.of("stop", "uninstall")) {
            JsonNode control = call(HttpMethod.POST, controlPath, engineer.token(),
                    Map.of("hostId", host.get("id").toString(), "action", action)).getBody().path("data");
            assertEquals("47.2.3.4", control.path("hostIp").asText());
            assertEquals("47.2.3.4", node.receivedControls.getLast().getHostIp());
            String id = control.path("controlId").asText();
            acceptControlResult(node, seq++, id, action, "47.2.3.4", true, "");
            assertEquals("completed", call(HttpMethod.GET, controlPath + "/" + id, engineer.token(), null)
                    .getBody().path("data").path("status").asText());
        }
    }

    @Test
    void hostAgentStatusTracksLifecycleWithoutChangingSourcesAndRejectsUninstalledControl() throws Exception {
        Account manager = account("agent-status");
        String projectId = createProject(manager, "Agent 状态项目");
        Account engineer = member(manager, projectId, "ENGINEER", "agent-status-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "agent-status-architect");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID tenant = manager.tenantId();
        UUID project = UUID.fromString(projectId);
        String controlPath = "/api/v1/projects/" + projectId + "/agents/control";

        // 1) Agent 上报（source=agent）→ installed，sources 含 agent
        sendAgentHost(node, 1, "10.0.1.4", "win-2019");
        Map<String, Object> host = hostAgentRow(tenant, project, "10.0.1.4");
        String hostId = host.get("id").toString();
        String originalSources = String.valueOf(host.get("sources"));
        String originalHostname = String.valueOf(host.get("hostname"));
        assertEquals("installed", host.get("agent_status"));
        assertNotNull(host.get("agent_last_seen_at"));
        assertTrue(originalSources.contains("agent"));
        JsonNode list = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/hosts?keyword=10.0.1.4",
                architect.token(), null).getBody().path("data");
        assertEquals(1, list.path("total").asInt());
        JsonNode summary = list.path("items").get(0);
        assertEquals("installed", summary.path("agentStatus").asText());
        assertTrue(summary.path("sources").toString().contains("\"agent\""));

        // 2) stop 成功回执 → stopped
        JsonNode stop = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId, "action", "stop")).getBody().path("data");
        assertEquals("issued", stop.path("status").asText());
        acceptControlResult(node, 2, stop.path("controlId").asText(), "stop", "10.0.1.4", true, "");
        host = hostAgentRow(tenant, project, "10.0.1.4");
        assertEquals("stopped", host.get("agent_status"));
        assertNotNull(host.get("agent_control_at"));

        // 3) uninstall 成功回执 → uninstalled；sources 与主机数据保持不变
        JsonNode uninstall = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId, "action", "uninstall")).getBody().path("data");
        assertEquals("issued", uninstall.path("status").asText());
        acceptControlResult(node, 3, uninstall.path("controlId").asText(), "uninstall", "10.0.1.4", true, "");
        host = hostAgentRow(tenant, project, "10.0.1.4");
        assertEquals("uninstalled", host.get("agent_status"));
        assertEquals(originalSources, String.valueOf(host.get("sources")));
        assertEquals(originalHostname, String.valueOf(host.get("hostname")));
        JsonNode detail = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/hosts/" + hostId,
                engineer.token(), null).getBody().path("data");
        assertEquals("uninstalled", detail.path("host").path("agentStatus").asText());
        assertTrue(detail.path("host").path("sources").toString().contains("\"agent\""));

        // 4) 已卸载主机拒绝重复控制（40901），不再下发给采集节点；架构师无 TASK 权限（40301）
        int controlsBefore = node.receivedControls.size();
        assertEquals(40901, call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId, "action", "uninstall")).getBody().path("code").asInt());
        assertEquals(controlsBefore, node.receivedControls.size());
        assertEquals(40301, call(HttpMethod.POST, controlPath, architect.token(),
                Map.of("hostId", hostId, "action", "stop")).getBody().path("code").asInt());

        // 5) 重装后 Agent 再次上报 → installed，可重新下发控制
        sendAgentHost(node, 4, "10.0.1.4", "win-2019");
        host = hostAgentRow(tenant, project, "10.0.1.4");
        assertEquals("installed", host.get("agent_status"));
        assertEquals(originalSources, String.valueOf(host.get("sources")));
        JsonNode again = call(HttpMethod.POST, controlPath, engineer.token(),
                Map.of("hostId", hostId, "action", "stop")).getBody().path("data");
        assertEquals("issued", again.path("status").asText());
    }
}
