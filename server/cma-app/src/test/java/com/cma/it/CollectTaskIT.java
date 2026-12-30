package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.node.v1.AuditBatch;
import com.cma.node.v1.AuditEntry;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.Connection;
import com.cma.node.v1.ConnectionBatch;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialDeleteRequest;
import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.CredentialStoreRequest;
import com.cma.node.v1.HostBatch;
import com.cma.node.v1.HostFailure;
import com.cma.node.v1.HostRecord;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.TaskControl;
import com.cma.node.v1.TaskEvent;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-07 采集任务后端（D-01、D-08）与迭代 1 退出标准补验：
 * 创建解析 IP/CIDR/主机名并去重（≤500）、权限与跨项目/租户隔离、节点离线结构化错误、
 * 下发 CollectTask 与取消 TaskControl、节点上报 TaskEvent/HostBatch/ConnectionBatch/AuditBatch
 * 按 (node_id, seq) 幂等落库、失败明细与只重试失败主机、凭据自动删除、归档项目上报拒绝、SSE 进度推送。
 */
class CollectTaskIT extends IntegrationTestBase {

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

    /** 模拟在线采集节点：捕获控制台下发的 CollectTask/TaskControl，自动确认凭据保存/删除 */
    private final class FakeNode {
        final UUID nodeId;
        final UUID tenantId;
        final UUID projectId;
        final List<CollectTask> receivedTasks = new CopyOnWriteArrayList<>();
        final List<TaskControl> receivedControls = new CopyOnWriteArrayList<>();
        final List<String> deletedAliases = new CopyOnWriteArrayList<>();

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
                        if (message.hasTaskControl()) {
                            receivedControls.add(message.getTaskControl());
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
                deletedAliases.add(request.getAlias());
                return CredentialResponse.newBuilder().setRequestId(request.getRequestId())
                        .setAlias(request.getAlias()).setAction("delete").setOk(true).build();
            }
            return null;
        }

        void disconnect() {
            sessions.close(nodeId.toString());
        }
    }

    private String saveCredential(String projectId, Account engineer, String nodeId, String alias,
                                  boolean autoDelete) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alias", alias);
        body.put("nodeId", nodeId);
        body.put("type", "ssh_key");
        body.put("username", "readonly");
        body.put("secret", "-----BEGIN OPENSSH PRIVATE KEY-----");
        body.put("autoDelete", autoDelete);
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/credentials",
                engineer.token(), body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("alias").asText();
    }

    private Map<String, Object> taskBody(String name, String nodeId, String method, List<String> targets,
                                         String credentialAlias) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("nodeId", nodeId);
        body.put("method", method);
        body.put("targets", targets);
        body.put("credentialAlias", credentialAlias);
        return body;
    }

    private String tasksPath(String projectId) {
        return "/api/v1/projects/" + projectId + "/collect-tasks";
    }

    private ResponseEntity<JsonNode> createTask(String projectId, Account engineer, Map<String, Object> body) {
        return call(HttpMethod.POST, tasksPath(projectId), engineer.token(), body);
    }

    private NodeMessage taskEvent(String taskId, String status, int percent, long seq, List<HostFailure> failures) {
        TaskEvent.Builder event = TaskEvent.newBuilder().setTaskId(taskId).setStatus(status).setPercent(percent)
                .addAllFailures(failures);
        return NodeMessage.newBuilder().setSeq(seq).setTaskEvent(event).build();
    }

    private boolean accept(FakeNode node, NodeMessage message) {
        return TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), message));
    }

    private void sendHostBatch(FakeNode node, String taskId, long seq, String ip, String hostname, String payload) {
        sendHostBatch(node, taskId, seq, ip, hostname, "ssh", payload);
    }

    private void sendHostBatch(FakeNode node, String taskId, long seq, String ip, String hostname, String source,
                               String payload) {
        NodeMessage message = NodeMessage.newBuilder().setSeq(seq)
                .setHostBatch(HostBatch.newBuilder().setTaskId(taskId)
                        .addHosts(HostRecord.newBuilder().setIp(ip).setHostname(hostname).setSource(source)
                                .setPayloadJson(ByteString.copyFromUtf8(payload))
                                .setCollectedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond())))
                .build();
        accept(node, message);
    }

    private void sendConnectionBatch(FakeNode node, long seq, String srcIp, String dstIp, int dstPort) {
        long ts = Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond();
        NodeMessage message = NodeMessage.newBuilder().setSeq(seq)
                .setConnectionBatch(ConnectionBatch.newBuilder()
                        .addItems(Connection.newBuilder().setSrcIp(srcIp).setDstIp(dstIp).setDstPort(dstPort)
                                .setProcess("java").setFirstSeen(ts - 30).setLastSeen(ts).setCount(3)))
                .build();
        accept(node, message);
    }

    private void sendAuditBatch(FakeNode node, Account engineer, long seq) {
        long ts = Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond();
        NodeMessage message = NodeMessage.newBuilder().setSeq(seq)
                .setAuditBatch(AuditBatch.newBuilder().addItems(AuditEntry.newBuilder()
                        .setHost("10.0.0.2").setCommand("hostname").setOperator(engineer.userId().toString())
                        .setTs(ts).setResult("ok")))
                .build();
        accept(node, message);
    }

    private int countRows(String table, String where, Object... args) {
        Integer count = jdbc.queryForObject("select count(*) from " + table + " where " + where, Integer.class, args);
        return count == null ? 0 : count;
    }

    private void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    @Test
    void createsResolvesTargetsDispatchesAndEnforcesPermissions() throws Exception {
        Account manager = account("create");
        String projectId = createProject(manager, "采集任务创建项目");
        Account engineer = member(manager, projectId, "ENGINEER", "create-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "create-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "create-customer");
        Account outsider = account("create-outsider");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);

        Map<String, Object> body = taskBody("生产采集", nodeId, "ssh",
                List.of("10.0.0.2", "10.0.0.0/30", "10.0.0.2", "WEB-01.Example.com.", " 10.0.0.1 "), "prod-ssh");
        body.put("jumpHosts", List.of(Map.of("address", "JUMP.Example.com:22", "credentialAlias", "prod-ssh")));
        body.put("items", List.of("system", "system"));
        body.put("perfDays", 14);
        body.put("concurrency", 100);

        ResponseEntity<JsonNode> created = createTask(projectId, engineer, body);
        assertEquals(HttpStatus.OK, created.getStatusCode(), String.valueOf(created.getBody()));
        JsonNode data = created.getBody().path("data");
        String taskId = data.path("id").asText();
        assertEquals("pending", data.path("status").asText());
        assertEquals(0, data.path("percent").asInt());
        assertEquals(List.of("10.0.0.2", "10.0.0.1", "web-01.example.com"), toList(data.path("targets")));
        assertEquals("prod-ssh", data.path("options").path("credentialAlias").asText());
        assertEquals("jump.example.com:22", data.path("options").path("jumpHosts").get(0).path("address").asText());
        assertEquals(List.of("system"), toList(data.path("options").path("items")));
        assertEquals(14, data.path("options").path("perfDays").asInt());
        assertFalse(data.path("options").path("samplingEnabled").asBoolean(true));
        assertFalse(data.path("options").has("credentialVersions"));
        assertFalse(data.path("sampling").path("enabled").asBoolean(true));
        assertEquals(0, data.path("sampling").path("total").asInt(-1));
        assertEquals(100, data.path("options").path("concurrency").asInt());
        assertEquals(engineer.userId().toString(), data.path("createdBy").asText());

        assertEquals(1, node.receivedTasks.size(), "创建任务应下发 CollectTask 到在线采集节点");
        CollectTask sent = node.receivedTasks.get(0);
        assertEquals(taskId, sent.getTaskId());
        assertEquals(projectId, sent.getProjectId());
        assertEquals("ssh", sent.getMethod());
        assertEquals(List.of("10.0.0.2", "10.0.0.1", "web-01.example.com"), sent.getTargetsList());
        assertEquals("prod-ssh", sent.getCredentialAlias());
        assertEquals("jump.example.com:22", sent.getJumpHosts(0).getAddress());
        assertEquals("prod-ssh", sent.getJumpHosts(0).getCredentialAlias());
        assertEquals(List.of("system"), sent.getItemsList());
        assertEquals(14, sent.getPerfDays());
        assertEquals(100, sent.getConcurrency());
        assertEquals(engineer.userId().toString(), sent.getOperator());

        // 列表与详情：WORKBENCH 角色可看，客户不可看
        for (Account viewer : List.of(manager, engineer, architect)) {
            ResponseEntity<JsonNode> list = call(HttpMethod.GET, tasksPath(projectId) + "?page=1&size=20",
                    viewer.token(), null);
            assertEquals(HttpStatus.OK, list.getStatusCode(), String.valueOf(list.getBody()));
            assertEquals(1, list.getBody().path("data").path("total").asLong());
            assertEquals(taskId, list.getBody().path("data").path("items").get(0).path("id").asText());
            ResponseEntity<JsonNode> detail = call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId,
                    viewer.token(), null);
            assertEquals(HttpStatus.OK, detail.getStatusCode(), String.valueOf(detail.getBody()));
            assertEquals("生产采集", detail.getBody().path("data").path("name").asText());
        }
        assertEquals(40301, call(HttpMethod.GET, tasksPath(projectId), customer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, customer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40301, call(HttpMethod.GET, tasksPath(projectId), outsider.token(), null)
                .getBody().path("code").asInt());
        assertEquals(40101, call(HttpMethod.GET, tasksPath(projectId), null, null)
                .getBody().path("code").asInt());
        assertEquals(40401, call(HttpMethod.GET, tasksPath(projectId) + "/" + UUID.randomUUID(), engineer.token(),
                null).getBody().path("code").asInt());

        // 写操作仅交付工程师（TASK）
        for (Account denied : List.of(manager, architect, customer)) {
            assertEquals(40301, createTask(projectId, denied, body).getBody().path("code").asInt());
            assertEquals(40301, call(HttpMethod.POST, tasksPath(projectId) + "/" + taskId + "/retry",
                    denied.token(), null).getBody().path("code").asInt());
            assertEquals(40301, call(HttpMethod.POST, tasksPath(projectId) + "/" + taskId + "/cancel",
                    denied.token(), null).getBody().path("code").asInt());
        }

        // 跨项目：看不到也访问不到其他项目的任务与节点
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "create-other-engineer");
        assertEquals(0, call(HttpMethod.GET, tasksPath(otherProjectId), otherEngineer.token(), null)
                .getBody().path("data").path("total").asLong());
        assertEquals(40401, call(HttpMethod.GET, tasksPath(otherProjectId) + "/" + taskId, otherEngineer.token(),
                null).getBody().path("code").asInt());
        assertEquals(40001, createTask(otherProjectId, otherEngineer, body).getBody().path("code").asInt(),
                "不能跨项目使用凭据与节点");
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("collect_task", "project_id = ?", UUID.fromString(otherProjectId))),
                "下发失败不保留任务记录");

        // 地址校验：非法地址 40001，超过 500 个 40002，其他字段校验 40001
        assertEquals(40001, createTask(projectId, engineer, taskBody("bad", nodeId, "ssh",
                List.of("999.1.1.1"), "prod-ssh")).getBody().path("code").asInt());
        assertEquals(40002, createTask(projectId, engineer, taskBody("too-many", nodeId, "ssh",
                List.of("10.0.0.0/23"), "prod-ssh")).getBody().path("code").asInt());
        assertEquals(40001, createTask(projectId, engineer, taskBody("missing-cred", nodeId, "ssh",
                List.of("10.0.0.1"), "missing")).getBody().path("code").asInt());
        Map<String, Object> badDays = taskBody("bad-days", nodeId, "ssh", List.of("10.0.0.1"), "prod-ssh");
        badDays.put("perfDays", 8);
        assertEquals(40001, createTask(projectId, engineer, badDays).getBody().path("code").asInt());
        Map<String, Object> badConcurrency = taskBody("bad-concurrency", nodeId, "ssh", List.of("10.0.0.1"),
                "prod-ssh");
        badConcurrency.put("concurrency", 201);
        assertEquals(40001, createTask(projectId, engineer, badConcurrency).getBody().path("code").asInt());
        Map<String, Object> winrmJump = taskBody("winrm-jump", nodeId, "winrm", List.of("10.0.0.1"), "prod-ssh");
        winrmJump.put("jumpHosts", List.of(Map.of("address", "jump:22", "credentialAlias", "prod-ssh")));
        assertEquals(40001, createTask(projectId, engineer, winrmJump).getBody().path("code").asInt());
        assertEquals(1, node.receivedTasks.size(), "校验失败不应下发到节点");

        // 节点离线：结构化错误 50301 且不保留任务
        node.disconnect();
        ResponseEntity<JsonNode> offline = createTask(projectId, engineer,
                taskBody("离线任务", nodeId, "ssh", List.of("10.0.0.1"), "prod-ssh"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, offline.getStatusCode());
        assertEquals(50301, offline.getBody().path("code").asInt());
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("collect_task", "project_id = ?", UUID.fromString(projectId))));
    }

    @Test
    void nodeReportsUpdateProgressPersistDataAndRetryOnlyFailedHosts() throws Exception {
        Account manager = account("report");
        String projectId = createProject(manager, "采集任务上报项目");
        Account engineer = member(manager, projectId, "ENGINEER", "report-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);

        ResponseEntity<JsonNode> created = createTask(projectId, engineer,
                taskBody("上报任务", nodeId, "ssh", List.of("10.0.0.2", "10.0.0.3"), "prod-ssh"));
        assertEquals(HttpStatus.OK, created.getStatusCode(), String.valueOf(created.getBody()));
        String taskId = created.getBody().path("data").path("id").asText();

        // running：更新状态与进度，重复 seq 不重复处理
        assertTrue(accept(node, taskEvent(taskId, "running", 50, 1, List.of())));
        JsonNode running = call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("data");
        assertEquals("running", running.path("status").asText());
        assertEquals(50, running.path("percent").asInt());
        assertFalse(running.path("startedAt").isNull());
        assertFalse(accept(node, taskEvent(taskId, "running", 99, 1, List.of())), "重复序号不再处理");
        assertEquals(50, call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("data").path("percent").asInt());

        // HostBatch：落库主机与快照，重复 seq 不重复写入
        String payload = "{\"schema_version\":1,\"source\":\"ssh\",\"system\":{\"hostname\":\"db-01\"}}";
        sendHostBatch(node, taskId, 2, "10.0.0.2", "db-01", payload);
        sendHostBatch(node, taskId, 2, "10.0.0.2", "db-01", payload);
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("host", "project_id = ? and ip = '10.0.0.2'::inet", UUID.fromString(projectId))));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("host_snapshot", "tenant_id = ? and source = 'ssh'", manager.tenantId())));
        assertEquals("db-01", TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForObject("select hostname from host where project_id = ? and ip = '10.0.0.2'::inet",
                        String.class, UUID.fromString(projectId))));

        // ConnectionBatch：按源 IP 解析源主机并去重合并
        sendConnectionBatch(node, 3, "10.0.0.2", "10.0.0.9", 3306);
        sendConnectionBatch(node, 3, "10.0.0.2", "10.0.0.9", 3306);
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("connection", "project_id = ? and dst_port = 3306", UUID.fromString(projectId))));

        // AuditBatch：命令审计写入 audit_log（COLLECT_COMMAND）
        sendAuditBatch(node, engineer, 4);
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'COLLECT_COMMAND'",
                UUID.fromString(projectId)));

        // completed 带失败明细：状态、进度、失败明细落库，凭据保留（autoDelete=false）
        accept(node, taskEvent(taskId, "completed", 100, 5,
                List.of(HostFailure.newBuilder().setTarget("10.0.0.3").setReason("credential_invalid")
                        .setDetail("authentication failed").build())));
        JsonNode completed = call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("data");
        assertEquals("completed", completed.path("status").asText());
        assertEquals(100, completed.path("percent").asInt());
        assertFalse(completed.path("finishedAt").isNull());
        assertEquals(1, completed.path("failures").size());
        assertEquals("10.0.0.3", completed.path("failures").get(0).path("target").asText());
        assertEquals("credential_invalid", completed.path("failures").get(0).path("reason").asText());
        assertEquals("authentication failed", completed.path("failures").get(0).path("detail").asText());
        assertEquals(1, countRows("credential", "project_id = ? and alias = 'prod-ssh'", UUID.fromString(projectId)));

        String retryPath = tasksPath(projectId) + "/" + taskId + "/retry";
        assertEquals(40001, call(HttpMethod.POST, retryPath, engineer.token(),
                Map.of("targets", List.of("10.0.0.2"))).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, retryPath, engineer.token(),
                Map.of("targets", List.of())).getBody().path("code").asInt());
        // 重试只针对失败主机：创建新任务并下发 CollectTask，目标只含 10.0.0.3
        ResponseEntity<JsonNode> retried = call(HttpMethod.POST, retryPath, engineer.token(),
                Map.of("targets", List.of("10.0.0.3"), "credentialAlias", "prod-ssh"));
        assertEquals(HttpStatus.OK, retried.getStatusCode(), String.valueOf(retried.getBody()));
        JsonNode retryData = retried.getBody().path("data");
        String retryTaskId = retryData.path("id").asText();
        assertNotEquals(taskId, retryTaskId);
        assertEquals(taskId, retryData.path("retryOf").asText());
        assertEquals(List.of("10.0.0.3"), toList(retryData.path("targets")));
        assertEquals("pending", retryData.path("status").asText());
        assertEquals(2, node.receivedTasks.size());
        assertEquals(retryTaskId, node.receivedTasks.get(1).getTaskId());
        assertEquals(List.of("10.0.0.3"), node.receivedTasks.get(1).getTargetsList());

        // 未结束的任务不能重试；取消下发 TaskControl 并把任务置为 cancelled
        assertEquals(40901, call(HttpMethod.POST, tasksPath(projectId) + "/" + retryTaskId + "/retry",
                engineer.token(), null).getBody().path("code").asInt());
        ResponseEntity<JsonNode> cancelled = call(HttpMethod.POST,
                tasksPath(projectId) + "/" + retryTaskId + "/cancel", engineer.token(), null);
        assertEquals(HttpStatus.OK, cancelled.getStatusCode(), String.valueOf(cancelled.getBody()));
        assertEquals("cancelled", cancelled.getBody().path("data").path("status").asText());
        assertFalse(cancelled.getBody().path("data").path("finishedAt").isNull());
        assertEquals(1, node.receivedControls.size());
        assertEquals(retryTaskId, node.receivedControls.get(0).getTaskId());
        assertEquals("cancel", node.receivedControls.get(0).getAction());
        assertEquals(40901, call(HttpMethod.POST, tasksPath(projectId) + "/" + retryTaskId + "/cancel",
                engineer.token(), null).getBody().path("code").asInt(), "已结束任务不能重复取消");
        assertEquals(40901, call(HttpMethod.POST, tasksPath(projectId) + "/" + retryTaskId + "/retry",
                engineer.token(), null).getBody().path("code").asInt(), "没有失败主机可重试");
    }

    @Test
    void deletesTerminalTasksWithDependentsAndRejectsActiveSampling() throws Exception {
        Account manager = account("delete");
        String projectId = createProject(manager, "采集任务删除项目");
        Account engineer = member(manager, projectId, "ENGINEER", "delete-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "delete-architect");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);

        // 进行中的任务不能删除
        String taskId = createTask(projectId, engineer,
                taskBody("失败任务", nodeId, "ssh", List.of("10.0.0.2", "10.0.0.3"), "prod-ssh"))
                .getBody().path("data").path("id").asText();
        assertEquals(40901, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("code").asInt());

        // 失败任务可删；重试任务保留，仅解除 retry_of 引用
        accept(node, taskEvent(taskId, "failed", 100, 1,
                List.of(HostFailure.newBuilder().setTarget("10.0.0.2").setReason("connect_timeout")
                        .setDetail("timeout").build())));
        ResponseEntity<JsonNode> retried = call(HttpMethod.POST, tasksPath(projectId) + "/" + taskId + "/retry",
                engineer.token(), null);
        String retryId = retried.getBody().path("data").path("id").asText();
        assertEquals(taskId, retried.getBody().path("data").path("retryOf").asText());

        for (Account denied : List.of(manager, architect)) {
            assertEquals(40301, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + taskId, denied.token(), null)
                    .getBody().path("code").asInt());
        }
        String otherProjectId = createProject(manager, "删除隔离项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "delete-other-engineer");
        assertEquals(40401, call(HttpMethod.DELETE, tasksPath(otherProjectId) + "/" + taskId,
                otherEngineer.token(), null).getBody().path("code").asInt());

        ResponseEntity<JsonNode> deleted = call(HttpMethod.DELETE, tasksPath(projectId) + "/" + taskId,
                engineer.token(), null);
        assertEquals(HttpStatus.OK, deleted.getStatusCode(), String.valueOf(deleted.getBody()));
        assertEquals(0, deleted.getBody().path("code").asInt());
        assertEquals(40401, call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("code").asInt());
        JsonNode kept = call(HttpMethod.GET, tasksPath(projectId) + "/" + retryId, engineer.token(), null)
                .getBody().path("data");
        assertEquals(retryId, kept.path("id").asText());
        assertTrue(kept.path("retryOf").isNull(), "删除原任务后保留重试任务并解除 retry_of 引用");
        assertEquals(40401, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + UUID.randomUUID(),
                engineer.token(), null).getBody().path("code").asInt());

        // 活动中的采样作业阻止删除（40901）；已结束的采样作业随任务清理
        String sampledId = createTask(projectId, engineer,
                taskBody("采样任务", nodeId, "ssh", List.of("10.0.0.4"), "prod-ssh"))
                .getBody().path("data").path("id").asText();
        accept(node, taskEvent(sampledId, "completed", 100, 2, List.of()));
        UUID projectUuid = UUID.fromString(projectId);
        UUID taskUuid = UUID.fromString(sampledId);
        UUID hostId = UUID.randomUUID();
        TenantContext.callAs(manager.tenantId().toString(), nodeId, () -> {
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname)"
                    + " values (?, ?, ?, '10.0.0.4'::inet, 'h')", hostId, manager.tenantId(), projectUuid);
            jdbc.update("""
                    insert into perf_sampling(id, tenant_id, project_id, task_id, node_id, host_id, target,
                        method, status, desired_status, revision, started_at, expires_at, issued_at, authorized_until)
                    values (?, ?, ?, ?, ?, ?, '10.0.0.4', 'ssh', 'running', 'running', 1,
                        now(), now() + interval '14 days', now(), now() + interval '90 minutes')
                    """, UUID.randomUUID(), manager.tenantId(), projectUuid, taskUuid, UUID.fromString(nodeId), hostId);
            return null;
        });
        assertEquals(40901, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + sampledId, engineer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> countRows("perf_sampling", "task_id = ?", taskUuid)));
        TenantContext.callAs(manager.tenantId().toString(), nodeId, () -> {
            jdbc.update("update perf_sampling set status='stopped', desired_status='stopped', stop_reason='manual'"
                    + " where task_id = ?", taskUuid);
            return null;
        });
        assertEquals(0, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + sampledId, engineer.token(), null)
                .getBody().path("code").asInt());
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> countRows("perf_sampling", "task_id = ?", taskUuid)));
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> countRows("perf_sampling_binding", "task_id = ?", taskUuid)));
    }

    @Test
    void samplingRequiresRetainedCredentialsAndNegotiationBeforeDispatch() throws Exception {
        Account manager = account("sampling");
        String projectId = createProject(manager, "性能采样合同项目");
        Account engineer = member(manager, projectId, "ENGINEER", "sampling-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "temporary", true);
        saveCredential(projectId, engineer, nodeId, "keep", false);
        var request = taskBody("采样", nodeId, "ssh", List.of("host"), "temporary");
        request.put("samplingEnabled", true);
        assertEquals(40001, createTask(projectId, engineer, request).getBody().path("code").asInt());
        request.put("credentialAlias", "keep");
        request.put("jumpHosts", List.of(Map.of("address", "jump", "credentialAlias", "temporary")));
        assertEquals(40001, createTask(projectId, engineer, request).getBody().path("code").asInt());
        request.remove("jumpHosts");
        assertEquals(40901, createTask(projectId, engineer, request).getBody().path("code").asInt());
        assertEquals(0, countRows("collect_task", "project_id = ?", UUID.fromString(projectId)));
        assertTrue(node.receivedTasks.isEmpty());
        assertTrue(node.deletedAliases.isEmpty());
        request.remove("samplingEnabled");
        request.put("perfDays", 14);
        JsonNode single = createTask(projectId, engineer, request).getBody().path("data");
        assertFalse(single.path("sampling").path("enabled").asBoolean(true));
        assertFalse(node.receivedTasks.getFirst().getSamplingEnabled());
    }

    @Test
    void autoDeletesCredentialOnlyWhenTaskCompleted() throws Exception {
        Account manager = account("autodelete");
        String projectId = createProject(manager, "凭据自动删除项目");
        Account engineer = member(manager, projectId, "ENGINEER", "autodelete-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "auto-ssh", true);

        String taskId = createTask(projectId, engineer,
                taskBody("自动删除任务", nodeId, "ssh", List.of("10.0.0.5"), "auto-ssh"))
                .getBody().path("data").path("id").asText();

        accept(node, taskEvent(taskId, "completed", 100, 1, List.of()));

        UUID projectUuid = UUID.fromString(projectId);
        awaitTrue(() -> node.deletedAliases.contains("auto-ssh")
                        && countRows("credential", "project_id = ? and alias = 'auto-ssh'", projectUuid) == 0
                        && countRows("audit_log", "project_id = ? and action = 'CREDENTIAL_USE'"
                        + " and detail->>'action' = 'auto_delete'", projectUuid) == 1,
                "任务成功状态落库后应异步删除节点 vault 与控制台凭据元数据");
        ResponseEntity<JsonNode> remaining = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/credentials",
                engineer.token(), null);
        assertFalse(remaining.getBody().path("data").findValuesAsText("alias").contains("auto-ssh"),
                "新建任务凭据下拉不应再出现已自动删除的凭据");
    }

    @Test
    void failedTaskKeepsAutoDeleteCredential() throws Exception {
        Account manager = account("autokeep");
        String projectId = createProject(manager, "凭据失败保留项目");
        Account engineer = member(manager, projectId, "ENGINEER", "autokeep-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "keep-ssh", true);

        String taskId = createTask(projectId, engineer,
                taskBody("失败保留任务", nodeId, "ssh", List.of("10.0.0.5"), "keep-ssh"))
                .getBody().path("data").path("id").asText();

        accept(node, taskEvent(taskId, "failed", 100, 1,
                List.of(HostFailure.newBuilder().setTarget("10.0.0.5").setReason("network_unreachable")
                        .setDetail("unreachable").build())));
        Thread.sleep(300);

        UUID projectUuid = UUID.fromString(projectId);
        assertEquals("failed", call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(), null)
                .getBody().path("data").path("status").asText());
        assertEquals(1, countRows("credential", "project_id = ? and alias = 'keep-ssh'", projectUuid),
                "任务失败不删除 autoDelete 凭据");
        assertFalse(node.deletedAliases.contains("keep-ssh"), "节点 vault 不应收到删除请求");
        assertEquals(0, countRows("audit_log", "project_id = ? and action = 'CREDENTIAL_USE'"
                + " and detail->>'action' = 'auto_delete'", projectUuid));
        ResponseEntity<JsonNode> remaining = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/credentials",
                engineer.token(), null);
        assertTrue(remaining.getBody().path("data").findValuesAsText("alias").contains("keep-ssh"),
                "失败任务后凭据仍可用于新建任务");
    }

    @Test
    void rejectsNodeReportsAndWritesForArchivedProject() throws Exception {
        Account manager = account("archived");
        String projectId = createProject(manager, "归档上报项目");
        Account engineer = member(manager, projectId, "ENGINEER", "archived-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);
        String taskId = createTask(projectId, engineer,
                taskBody("归档任务", nodeId, "ssh", List.of("10.0.0.2"), "prod-ssh"))
                .getBody().path("data").path("id").asText();

        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals("stopped", TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForObject("select status from collect_task where id = ?", String.class,
                        UUID.fromString(taskId))));

        // 节点上报被拒绝：TaskEvent / HostBatch / ConnectionBatch / AuditBatch 均返回 40302 且不落库
        BizException eventError = assertThrows(BizException.class,
                () -> accept(node, taskEvent(taskId, "running", 80, 1, List.of())));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, eventError.errorCode());
        BizException hostError = assertThrows(BizException.class,
                () -> sendHostBatch(node, taskId, 2, "10.0.0.2", "db-01", "{\"schema_version\":1}"));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, hostError.errorCode());
        BizException connError = assertThrows(BizException.class,
                () -> sendConnectionBatch(node, 3, "10.0.0.2", "10.0.0.9", 3306));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, connError.errorCode());
        BizException auditError = assertThrows(BizException.class, () -> sendAuditBatch(node, engineer, 4));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, auditError.errorCode());

        assertEquals("stopped", TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForObject("select status from collect_task where id = ?", String.class,
                        UUID.fromString(taskId))));
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("host_snapshot", "tenant_id = ?", manager.tenantId())));
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("connection", "project_id = ?", UUID.fromString(projectId))));
        assertEquals(0, countRows("audit_log", "project_id = ? and action = 'COLLECT_COMMAND'",
                UUID.fromString(projectId)));
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("node_upload", "node_id = ?", UUID.fromString(nodeId))),
                "被拒绝的上报不消耗序号账本");

        // 归档项目写接口 40302，读接口仍可访问
        assertEquals(40302, createTask(projectId, engineer,
                taskBody("归档后新建", nodeId, "ssh", List.of("10.0.0.1"), "prod-ssh")).getBody().path("code").asInt());
        assertEquals(40302, call(HttpMethod.POST, tasksPath(projectId) + "/" + taskId + "/cancel",
                engineer.token(), null).getBody().path("code").asInt());
        assertEquals(40302, call(HttpMethod.DELETE, tasksPath(projectId) + "/" + taskId,
                engineer.token(), null).getBody().path("code").asInt());
        assertEquals(HttpStatus.OK, call(HttpMethod.GET, tasksPath(projectId) + "/" + taskId, engineer.token(),
                null).getStatusCode());
    }

    @Test
    void mergesHostsFromMultipleSourcesWithFieldPriorityAndSnapshots() throws Exception {
        Account manager = account("merge");
        String projectId = createProject(manager, "主机合并项目");
        Account engineer = member(manager, projectId, "ENGINEER", "merge-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);
        String taskId = createTask(projectId, engineer,
                taskBody("合并任务", nodeId, "ssh", List.of("10.0.0.20", "web-01"), "prod-ssh"))
                .getBody().path("data").path("id").asText();

        String sshPayload = "{\"schema_version\":1,\"source\":\"ssh\",\"system\":{\"hostname\":\"db-01\","
                + "\"os_name\":\"centos\",\"os_version\":\"7.9\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592}}";
        String importPayload = "{\"schema_version\":1,\"source\":\"import\","
                + "\"system\":{\"hostname\":\"import-host\",\"os_name\":\"import-os\",\"os_version\":\"1.0\"},"
                + "\"resources\":{\"vcpu\":2,\"mem_bytes\":2147483648}}";
        String agentPayload = "{\"schema_version\":1,\"source\":\"agent\",\"system\":{\"hostname\":\"db-01\"},"
                + "\"resources\":{\"vcpu\":8,\"mem_bytes\":17179869184}}";

        sendHostBatch(node, taskId, 2, "10.0.0.20", "db-01", "ssh", sshPayload);
        sendHostBatch(node, taskId, 3, "10.0.0.20", "db-01", "import", importPayload);
        sendHostBatch(node, taskId, 4, "10.0.0.20", "db-01", "agent", agentPayload);

        UUID projectUuid = UUID.fromString(projectId);
        Map<String, Object> merged = TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(1, countRows("host", "project_id = ? and ip = '10.0.0.20'::inet", projectUuid));
            return jdbc.queryForMap("select hostname, os_name, os_version, vcpu, mem_gb,"
                    + " array_to_string(sources, ',') as sources, field_sources::text as field_sources,"
                    + " host(ip) as ip from host where project_id = ? and ip = '10.0.0.20'::inet", projectUuid);
        });
        assertEquals("10.0.0.20", merged.get("ip"));
        assertEquals("db-01", merged.get("hostname"));
        assertEquals("centos", merged.get("os_name"));
        assertEquals("7.9", merged.get("os_version"));
        assertEquals(8, ((Number) merged.get("vcpu")).intValue());
        assertEquals(16, ((Number) merged.get("mem_gb")).intValue());
        assertEquals("agent,ssh,import", merged.get("sources"));
        JsonNode fieldSources = new ObjectMapper().readTree((String) merged.get("field_sources"));
        assertEquals("agent", fieldSources.path("hostname").asText());
        assertEquals("ssh", fieldSources.path("os_name").asText());
        assertEquals("ssh", fieldSources.path("os_version").asText());
        assertEquals("agent", fieldSources.path("vcpu").asText());
        assertEquals("agent", fieldSources.path("mem_gb").asText());

        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(3, countRows("host_snapshot", "tenant_id = ? and source in ('ssh','import','agent')",
                    manager.tenantId()));
            assertEquals(1, countRows("host_snapshot", "tenant_id = ? and source = 'ssh'"
                    + " and payload->'system'->>'os_name' = 'centos'", manager.tenantId()));
            assertEquals(1, countRows("host_snapshot", "tenant_id = ? and source = 'import'"
                    + " and payload->'system'->>'os_name' = 'import-os'", manager.tenantId()));
            assertEquals(1, countRows("host_snapshot", "tenant_id = ? and source = 'agent'"
                    + " and payload->'resources'->>'vcpu' = '8'", manager.tenantId()));
            return null;
        });

        // IP 为空按主机名匹配；后续带 IP 的同名记录补齐 IP 合并为同一条主机记录
        sendHostBatch(node, taskId, 5, "", "web-01", "import",
                "{\"schema_version\":1,\"system\":{\"os_name\":\"import-os\"}}");
        Map<String, Object> nameOnly = TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForMap("select host(ip) as ip, hostname, os_name from host"
                        + " where project_id = ? and hostname = 'web-01'", projectUuid));
        assertNull(nameOnly.get("ip"));
        assertEquals("import-os", nameOnly.get("os_name"));

        sendHostBatch(node, taskId, 6, "10.0.0.30", "web-01", "ssh",
                "{\"schema_version\":1,\"system\":{\"os_name\":\"ubuntu\"},\"resources\":{\"vcpu\":2}}");
        Map<String, Object> adopted = TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(1, countRows("host", "project_id = ? and lower(hostname) = 'web-01'", projectUuid));
            return jdbc.queryForMap("select host(ip) as ip, hostname, os_name, vcpu,"
                    + " array_to_string(sources, ',') as sources from host where project_id = ?"
                    + " and lower(hostname) = 'web-01'", projectUuid);
        });
        assertEquals("10.0.0.30", adopted.get("ip"));
        assertEquals("ubuntu", adopted.get("os_name"));
        assertEquals(2, ((Number) adopted.get("vcpu")).intValue());
        assertEquals("ssh,import", adopted.get("sources"));
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(2, countRows("host_snapshot", "tenant_id = ? and source in ('ssh','import')"
                    + " and host_id = (select id from host where project_id = ? and hostname = 'web-01')",
                    manager.tenantId(), projectUuid));
            return null;
        });
    }

    @Test
    void isolatesHostMergeByProjectAndRejectsArchivedProjectWrites() throws Exception {
        Account manager = account("isolation");
        String projectA = createProject(manager, "合并隔离项目A");
        String projectB = createProject(manager, "合并隔离项目B");
        Account engineerA = member(manager, projectA, "ENGINEER", "isolation-a");
        Account engineerB = member(manager, projectB, "ENGINEER", "isolation-b");
        String nodeA = registerNode(projectA, engineerA, "collect");
        String nodeB = registerNode(projectB, engineerB, "collect");
        FakeNode fakeA = new FakeNode(manager.tenantId(), UUID.fromString(projectA), nodeA);
        FakeNode fakeB = new FakeNode(manager.tenantId(), UUID.fromString(projectB), nodeB);
        fakeA.connect();
        fakeB.connect();
        saveCredential(projectA, engineerA, nodeA, "ssh-a", false);
        saveCredential(projectB, engineerB, nodeB, "ssh-b", false);
        String taskA = createTask(projectA, engineerA,
                taskBody("A任务", nodeA, "ssh", List.of("10.0.0.50"), "ssh-a"))
                .getBody().path("data").path("id").asText();
        String taskB = createTask(projectB, engineerB,
                taskBody("B任务", nodeB, "ssh", List.of("10.0.0.50"), "ssh-b"))
                .getBody().path("data").path("id").asText();

        sendHostBatch(fakeA, taskA, 2, "10.0.0.50", "db-a", "ssh",
                "{\"schema_version\":1,\"system\":{\"hostname\":\"db-a\",\"os_name\":\"centos\"}}");
        sendHostBatch(fakeB, taskB, 2, "10.0.0.50", "db-b", "ssh",
                "{\"schema_version\":1,\"system\":{\"hostname\":\"db-b\",\"os_name\":\"ubuntu\"}}");

        UUID projectAUuid = UUID.fromString(projectA);
        UUID projectBUuid = UUID.fromString(projectB);
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals("db-a", jdbc.queryForObject("select hostname from host where project_id = ?"
                    + " and ip = '10.0.0.50'::inet", String.class, projectAUuid));
            assertEquals("db-b", jdbc.queryForObject("select hostname from host where project_id = ?"
                    + " and ip = '10.0.0.50'::inet", String.class, projectBUuid));
            return null;
        });

        // 归档项目拒绝主机上报写入
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectA + "/archive",
                manager.token(), null).getStatusCode());
        BizException archived = assertThrows(BizException.class,
                () -> sendHostBatch(fakeA, taskA, 3, "10.0.0.50", "db-a-changed", "agent",
                        "{\"schema_version\":1,\"system\":{\"os_name\":\"changed\"}}"));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, archived.errorCode());
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(1, countRows("host", "project_id = ?", projectAUuid));
            assertEquals(1, countRows("host_snapshot", "tenant_id = ? and host_id ="
                    + " (select id from host where project_id = ?)", manager.tenantId(), projectAUuid));
            assertEquals("centos", jdbc.queryForObject("select os_name from host where project_id = ?"
                    + " and ip = '10.0.0.50'::inet", String.class, projectAUuid));
            return null;
        });
    }

    @Test
    void detectsMiddlewareAndInfersRolesFromHostSnapshots() throws Exception {
        Account manager = account("detect");
        String projectId = createProject(manager, "中间件识别项目");
        Account engineer = member(manager, projectId, "ENGINEER", "detect-engineer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);
        String taskId = createTask(projectId, engineer,
                taskBody("识别任务", nodeId, "ssh", List.of("10.0.0.60"), "prod-ssh"))
                .getBody().path("data").path("id").asText();

        String sshPayload = "{\"schema_version\":1,\"source\":\"ssh\",\"system\":{\"hostname\":\"app-01\"},"
                + "\"network\":{\"listening_ports\":["
                + "{\"protocol\":\"tcp\",\"address\":\"0.0.0.0\",\"port\":80,\"process\":\"nginx\",\"pid\":101},"
                + "{\"protocol\":\"tcp\",\"address\":\"0.0.0.0\",\"port\":3306,\"process\":\"mysqld\",\"pid\":300}]},"
                + "\"software\":{\"processes\":["
                + "{\"pid\":101,\"user\":\"root\",\"comm\":\"nginx\",\"args\":\"nginx: master process\"},"
                + "{\"pid\":300,\"user\":\"mysql\",\"comm\":\"mysqld\",\"args\":\"/usr/sbin/mysqld\"}],"
                + "\"packages\":[{\"name\":\"nginx\",\"version\":\"1.20.1-10.el8\",\"arch\":\"x86_64\","
                + "\"source\":\"rpm\"},{\"name\":\"mysql-server\",\"version\":\"8.0.36\",\"arch\":\"x86_64\","
                + "\"source\":\"rpm\"}]},"
                + "\"storage\":{\"mounts\":[{\"source\":\"10.0.0.10:/data\",\"mountpoint\":\"/mnt/nfs\","
                + "\"fstype\":\"nfs4\"}]}}";
        sendHostBatch(node, taskId, 2, "10.0.0.60", "app-01", "ssh", sshPayload);

        UUID projectUuid = UUID.fromString(projectId);
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(2, countRows("host_middleware", "project_id = ?", projectUuid));
            assertEquals("1.20.1-10.el8", jdbc.queryForObject("select version from host_middleware"
                    + " where project_id = ? and type = 'nginx'", String.class, projectUuid));
            assertEquals("8.0.36", jdbc.queryForObject("select version from host_middleware"
                    + " where project_id = ? and type = 'mysql'", String.class, projectUuid));
            assertEquals("mysqld", jdbc.queryForObject("select evidence->>'processName' from host_middleware"
                    + " where project_id = ? and type = 'mysql'", String.class, projectUuid));
            assertEquals("package", jdbc.queryForObject("select evidence->>'versionSource' from host_middleware"
                    + " where project_id = ? and type = 'mysql'", String.class, projectUuid));
            assertEquals("database,file,web", jdbc.queryForObject("select array_to_string(roles, ',') from host"
                    + " where project_id = ? and ip = '10.0.0.60'::inet", String.class, projectUuid));
            return null;
        });

        // 低优先级导入快照（无运行时清单）不覆盖已识别结果
        sendHostBatch(node, taskId, 3, "10.0.0.60", "app-01", "import",
                "{\"schema_version\":1,\"system\":{\"hostname\":\"app-01\"}}");
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(2, countRows("host_middleware", "project_id = ?", projectUuid));
            assertEquals("database,file,web", jdbc.queryForObject("select array_to_string(roles, ',') from host"
                    + " where project_id = ? and ip = '10.0.0.60'::inet", String.class, projectUuid));
            return null;
        });

        // 最新高优先级快照重新计算后替换旧结果（nginx 已移除）
        sendHostBatch(node, taskId, 4, "10.0.0.60", "app-01", "ssh",
                "{\"schema_version\":1,\"network\":{\"listening_ports\":[{\"protocol\":\"tcp\",\"port\":3306,"
                        + "\"process\":\"mysqld\",\"pid\":300}]},\"software\":{\"processes\":[{\"pid\":300,"
                        + "\"comm\":\"mysqld\",\"args\":\"/usr/sbin/mysqld\"}],\"packages\":[{\"name\":"
                        + "\"mysql-server\",\"version\":\"8.0.36\",\"source\":\"rpm\"}]}}");
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            assertEquals(1, countRows("host_middleware", "project_id = ?", projectUuid));
            assertEquals(1, countRows("host_middleware", "project_id = ? and type = 'mysql'", projectUuid));
            assertEquals("database", jdbc.queryForObject("select array_to_string(roles, ',') from host"
                    + " where project_id = ? and ip = '10.0.0.60'::inet", String.class, projectUuid));
            return null;
        });
    }

    @Test
    void streamsTaskSnapshotIsolatedByProjectAndPermission() throws Exception {
        Account manager = account("stream");
        String projectId = createProject(manager, "任务推送项目");
        Account engineer = member(manager, projectId, "ENGINEER", "stream-engineer");
        Account customer = member(manager, projectId, "CUSTOMER", "stream-customer");
        String nodeId = registerNode(projectId, engineer, "collect");
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "prod-ssh", false);
        String taskId = createTask(projectId, engineer,
                taskBody("推送任务", nodeId, "ssh", List.of("10.0.0.2"), "prod-ssh"))
                .getBody().path("data").path("id").asText();

        String streamPath = "/api/v1/stream/projects/" + projectId + "/collect-tasks";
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
            assertNotNull(data, "订阅后应立即收到一次任务列表快照");
            JsonNode tasks = new ObjectMapper().readTree(data);
            assertEquals(1, tasks.size());
            assertEquals(taskId, tasks.get(0).path("id").asText());
            assertEquals("pending", tasks.get(0).path("status").asText());
            assertFalse(tasks.get(0).path("sampling").path("enabled").asBoolean(true));
            assertFalse(tasks.get(0).path("options").has("credentialVersions"));
        }

        // 同租户另一个项目：推送按项目隔离
        String otherProjectId = createProject(manager, "任务推送另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "stream-other-engineer");
        HttpResponse<InputStream> other = client.send(streamRequest(
                "/api/v1/stream/projects/" + otherProjectId + "/collect-tasks", otherEngineer.token()),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = other.body()) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
            String data = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data = line.substring("data:".length()).trim();
                    break;
                }
            }
            assertNotNull(data);
            assertEquals(0, new ObjectMapper().readTree(data).size(), "其他项目看不到本项目的任务");
        }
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

    private static List<String> toList(JsonNode array) {
        List<String> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
