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
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-04 云 API 同步：阿里云（D-02、ADR-13）：
 * 触发权限/校验/归档/审计/节点离线回滚；云资源与缺失项入库与查询；多来源合并优先级（agent > cloud_api）；
 * 无实例地域摘要不创建主机；凭据明文（AK/SK）不落控制台库与审计。
 */
class CloudSyncIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";
    private static final String AK_MARKER = "LTAI-ak-marker-value";
    private static final String SK_MARKER = "sk-marker-secret-value";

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
        final List<CollectTask> receivedTasks = new CopyOnWriteArrayList<>();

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

    private void saveCredential(String projectId, Account engineer, String nodeId, String alias, String type,
                                String username, String secret) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alias", alias);
        body.put("nodeId", nodeId);
        body.put("type", type);
        body.put("username", username);
        body.put("secret", secret);
        body.put("autoDelete", false);
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/credentials",
                engineer.token(), body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
    }

    private Map<String, Object> triggerBody(String nodeId, String provider, List<String> regions,
                                            String alias, Integer perfDays) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nodeId", nodeId);
        body.put("provider", provider);
        body.put("regions", regions);
        body.put("credentialAlias", alias);
        if (perfDays != null) {
            body.put("perfDays", perfDays);
        }
        return body;
    }

    private void sendHostBatch(FakeNode node, long seq, HostRecord record) {
        NodeMessage msg = NodeMessage.newBuilder().setSeq(seq)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(record)).build();
        assertTrue(TenantContext.callAs(node.tenantId.toString(), node.nodeId.toString(),
                () -> nodeRegistry.accept(node.record(), msg)));
    }

    private HostRecord cloudRecord(String ip, String hostname, String payloadJson) {
        return HostRecord.newBuilder().setIp(ip).setHostname(hostname).setSource("cloud_api")
                .setPayloadJson(ByteString.copyFromUtf8(payloadJson)).setCollectedAt(Instant.now().getEpochSecond())
                .build();
    }

    @Test
    void triggerPermissionsValidationAuditAndCredentialSecrecy() throws Exception {
        Account manager = account("cloud-sync");
        String projectId = createProject(manager, "云同步触发项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-sync-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "cloud-sync-architect");
        Account customer = member(manager, projectId, "CUSTOMER", "cloud-sync-customer");
        Account outsider = account("cloud-sync-outsider");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();

        saveCredential(projectId, engineer, nodeId, "ali-ro", "cloud_ak_sk", AK_MARKER, SK_MARKER);
        saveCredential(projectId, engineer, nodeId, "ssh-main", "ssh_key", "root", "ssh-secret-marker");

        // 控制台库与审计不落 AK/SK 明文
        Map<String, Object> credRow = TenantContext.callAs(manager.tenantId().toString(), null,
                () -> jdbc.queryForMap("select credential_type from credential where project_id = ? and alias = 'ali-ro'",
                        UUID.fromString(projectId)));
        assertEquals("cloud_ak_sk", credRow.get("credential_type"));
        String auditText = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select coalesce(string_agg(detail::text, ' '), '') from audit_log where project_id = ?",
                String.class, UUID.fromString(projectId)));
        assertFalse(auditText.contains(AK_MARKER), "AK 不应出现在审计日志");
        assertFalse(auditText.contains(SK_MARKER), "SK 不应出现在审计日志");
        String hostText = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select coalesce(string_agg(hs.payload::text, ' '), '') from host_snapshot hs"
                        + " join host h on h.id = hs.host_id where h.project_id = ?",
                String.class, UUID.fromString(projectId)));
        assertFalse(hostText.contains(AK_MARKER));
        assertFalse(hostText.contains(SK_MARKER));

        String path = "/api/v1/projects/" + projectId + "/cloud-sync";
        ResponseEntity<JsonNode> ok = call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou", "cn-beijing"), "ali-ro", 14));
        assertEquals(HttpStatus.OK, ok.getStatusCode(), String.valueOf(ok.getBody()));
        JsonNode taskData = ok.getBody().path("data");
        assertEquals("cloud_api", taskData.path("method").asText());
        assertEquals(List.of("aliyun:cn-hangzhou", "aliyun:cn-beijing"), textList(taskData.path("targets")));
        assertEquals("pending", taskData.path("status").asText());
        assertEquals(1, node.receivedTasks.size());
        CollectTask dispatched = node.receivedTasks.get(0);
        assertEquals("cloud_api", dispatched.getMethod());
        assertEquals(List.of("aliyun:cn-hangzhou", "aliyun:cn-beijing"), dispatched.getTargetsList());
        assertEquals(List.of("cloud_resources", "metrics"), dispatched.getItemsList());
        assertEquals(14, dispatched.getPerfDays());
        assertEquals("ali-ro", dispatched.getCredentialAlias());
        assertEquals(1, countRows("collect_task", "project_id = ?", UUID.fromString(projectId)));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'",
                UUID.fromString(projectId)));

        // 权限：仅交付工程师（TASK）
        for (Account denied : List.of(manager, architect, customer, outsider)) {
            assertEquals(40301, call(HttpMethod.POST, path, denied.token(),
                    triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14))
                    .getBody().path("code").asInt());
        }
        assertEquals(40101, call(HttpMethod.POST, path, null,
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14)).getBody().path("code").asInt());

        // 查询接口：VIEW 角色可查；客户角色未定版返回 40303；非成员 40301
        for (String query : List.of("cloud-resources", "cloud-supplements")) {
            String queryPath = "/api/v1/projects/" + projectId + "/" + query;
            assertEquals(HttpStatus.OK,
                    call(HttpMethod.GET, queryPath, engineer.token(), null).getStatusCode());
            assertEquals(40303, call(HttpMethod.GET, queryPath, customer.token(), null)
                    .getBody().path("code").asInt());
            assertEquals(40301, call(HttpMethod.GET, queryPath, outsider.token(), null)
                    .getBody().path("code").asInt());
        }

        // 参数校验
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aws", List.of("cn-hangzhou"), "ali-ro", 14)).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of(), "ali-ro", 14)).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 5)).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ssh-main", 14)).getBody().path("code").asInt());
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "missing", 14)).getBody().path("code").asInt());

        // 跨项目凭据不可用
        String otherProjectId = createProject(manager, "另一个项目");
        Account otherEngineer = member(manager, otherProjectId, "ENGINEER", "cloud-sync-other");
        assertEquals(40001, call(HttpMethod.POST, "/api/v1/projects/" + otherProjectId + "/cloud-sync",
                otherEngineer.token(), triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14))
                .getBody().path("code").asInt());

        // 节点离线：关闭节点会话后任务回滚且不写审计
        assertTrue(sessions.close(nodeId));
        assertEquals(50301, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14))
                .getBody().path("code").asInt());
        assertEquals(1, countRows("collect_task", "project_id = ?", UUID.fromString(projectId)));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'",
                UUID.fromString(projectId)));

        // 归档项目写操作 40302
        assertEquals(HttpStatus.OK, call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/archive",
                manager.token(), null).getStatusCode());
        assertEquals(40302, call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14)).getBody().path("code").asInt());
    }

    @Test
    void cloudHostBatchIngestsResourcesSupplementsAndRespectsSourcePriority() throws Exception {
        Account manager = account("cloud-ingest");
        String projectId = createProject(manager, "云资源入库项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-ingest-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "cloud-ingest-architect");
        Account outsider = account("cloud-ingest-outsider");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID projectUuid = UUID.fromString(projectId);

        String instancePayload = "{"
                + "\"system\":{\"hostname\":\"ecs-web-1\",\"os_name\":\"CentOS 7.9\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\"},"
                + "\"cloud_resources\":{"
                + "  \"disks\":[{\"id\":\"d-1\",\"name\":\"sys\"}],"
                + "  \"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"main\"}],"
                + "  \"buckets\":[{\"name\":\"oss-b1\"}]"
                + "},"
                + "\"supplements\":["
                + "  {\"item\":\"memory_usage\",\"reason\":\"未装云监控组件\",\"fallback\":\"host_collect\"},"
                + "  {\"item\":\"alb_nlb\",\"reason\":\"仅覆盖经典 SLB\",\"fallback\":\"customer_import\"}"
                + "]}";
        sendHostBatch(node, 1, cloudRecord("10.0.2.5", "ecs-web-1", instancePayload));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select hostname, os_name, vcpu, sources from host where project_id = ? and ip = '10.0.2.5'::inet",
                projectUuid));
        assertEquals("ecs-web-1", host.get("hostname"));
        assertEquals("CentOS 7.9", host.get("os_name"));
        assertEquals(4, host.get("vcpu"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));
        Integer snapshots = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select count(*) from host_snapshot hs join host h on h.id = hs.host_id"
                        + " where h.project_id = ? and hs.source = 'cloud_api'", Integer.class, projectUuid));
        assertEquals(1, snapshots);

        // 云资源与 ADR-13 缺失项入库
        assertEquals(3, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_resource", "project_id = ? and provider = 'aliyun'", projectUuid)));
        assertEquals(2, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement", "project_id = ? and provider = 'aliyun'", projectUuid)));

        // 查询接口（VIEW）与筛选
        ResponseEntity<JsonNode> resources = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-resources?provider=aliyun&resourceKind=disk",
                architect.token(), null);
        assertEquals(HttpStatus.OK, resources.getStatusCode(), String.valueOf(resources.getBody()));
        JsonNode resourceList = resources.getBody().path("data");
        assertEquals(1, resourceList.size());
        assertEquals("d-1", resourceList.get(0).path("resourceId").asText());
        assertEquals("disk", resourceList.get(0).path("resourceKind").asText());

        ResponseEntity<JsonNode> supplements = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-supplements?provider=aliyun", architect.token(), null);
        assertEquals(HttpStatus.OK, supplements.getStatusCode(), String.valueOf(supplements.getBody()));
        JsonNode supList = supplements.getBody().path("data");
        assertEquals(2, supList.size());
        List<String> fallbacks = new java.util.ArrayList<>();
        supList.forEach(n -> fallbacks.add(n.path("fallback").asText()));
        assertTrue(fallbacks.contains("host_collect"));
        assertTrue(fallbacks.contains("customer_import"));
        assertEquals(40301, call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/cloud-resources",
                outsider.token(), null).getBody().path("code").asInt());

        // 多来源合并优先级：agent 覆盖 cloud_api 字段；随后 cloud_api 再报不能覆盖 agent 字段
        String agentPayload = "{\"system\":{\"hostname\":\"agent-host\",\"os_name\":\"Ubuntu 22.04\"},"
                + "\"resources\":{\"vcpu\":8}}";
        HostRecord agentRecord = HostRecord.newBuilder().setIp("10.0.2.5").setHostname("agent-host")
                .setSource("agent").setPayloadJson(ByteString.copyFromUtf8(agentPayload))
                .setCollectedAt(Instant.now().getEpochSecond()).build();
        NodeMessage agentMsg = NodeMessage.newBuilder().setSeq(2)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(agentRecord)).build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), agentMsg)));
        sendHostBatch(node, 3, cloudRecord("10.0.2.5", "ecs-renamed",
                "{\"system\":{\"hostname\":\"ecs-renamed\",\"os_name\":\"CentOS 7.9\"},"
                        + "\"resources\":{\"vcpu\":2},\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\"}}"));

        Map<String, Object> merged = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select hostname, os_name, vcpu from host where project_id = ? and ip = '10.0.2.5'::inet",
                projectUuid));
        assertEquals("agent-host", merged.get("hostname"));
        assertEquals("Ubuntu 22.04", merged.get("os_name"));
        assertEquals(8, merged.get("vcpu"));

        // 无实例地域摘要记录：入库云资源与缺失项但不创建主机
        String summaryPayload = "{"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-shanghai\",\"summary\":true},"
                + "\"cloud_resources\":{\"eips\":[{\"id\":\"eip-1\",\"name\":\"nat-eip\"}]},"
                + "\"supplements\":[{\"item\":\"alb_nlb\",\"reason\":\"仅覆盖经典 SLB\",\"fallback\":\"customer_import\"}]"
                + "}";
        sendHostBatch(node, 4, cloudRecord("", "aliyun-cn-shanghai-summary", summaryPayload));
        assertEquals(0, TenantContext.callAs(manager.tenantId().toString(), null, () -> countRows("host",
                "project_id = ? and hostname = 'aliyun-cn-shanghai-summary'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null, () -> countRows("cloud_resource",
                "project_id = ? and region = 'cn-shanghai' and resource_kind = 'eip'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null, () -> countRows(
                "cloud_sync_supplement", "project_id = ? and region = 'cn-shanghai'", projectUuid)));
    }

    @Test
    void cloudResyncMatchesByInstanceIdUpdatesHostAndDeletesStaleData() throws Exception {
        Account manager = account("cloud-resync");
        String projectId = createProject(manager, "云二次同步项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-resync-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID projectUuid = UUID.fromString(projectId);

        String first = "{"
                + "\"system\":{\"hostname\":\"ecs-web-1\",\"os_name\":\"CentOS\",\"os_version\":\"7.9\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\"},"
                + "\"cloud_resources\":{\"disks\":[{\"id\":\"d-old\",\"name\":\"old\"}],"
                + "\"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"old-vpc\"}]}}";
        sendHostBatch(node, 1, cloudRecord("10.0.2.5", "ecs-web-1", first));

        UUID hostId = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select id from host where project_id = ? and ip = '10.0.2.5'::inet", UUID.class, projectUuid));
        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(2, countRows("cloud_resource", "project_id = ? and provider = 'aliyun'", projectUuid));

        // 云端修改 VPC 与私有 IP 后再次同步：按 instance_id 命中同一主机并刷新字段，清理陈旧资源
        String second = "{"
                + "\"system\":{\"hostname\":\"ecs-renamed\",\"os_name\":\"Ubuntu\",\"os_version\":\"22.04\"},"
                + "\"resources\":{\"vcpu\":8,\"mem_bytes\":17179869184},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\","
                + "\"vpc_id\":\"vpc-2\"},"
                + "\"cloud_resources\":{\"disks\":[{\"id\":\"d-new\",\"name\":\"new\"}],"
                + "\"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"new-vpc\"}]}}";
        sendHostBatch(node, 2, cloudRecord("10.0.2.9", "ecs-renamed", second));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select id, host(ip) as ip, hostname, os_name, os_version, vcpu, mem_gb from host"
                        + " where project_id = ?", projectUuid));
        assertEquals(hostId, host.get("id"));
        assertEquals("10.0.2.9", host.get("ip"));
        assertEquals("ecs-renamed", host.get("hostname"));
        assertEquals("Ubuntu", host.get("os_name"));
        assertEquals("22.04", host.get("os_version"));
        assertEquals(8, host.get("vcpu"));
        assertEquals(16, host.get("mem_gb"));
        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(2, countRows("host_snapshot", "tenant_id = ? and host_id = ?", manager.tenantId(), hostId));
        assertEquals(0, countRows("cloud_resource",
                "project_id = ? and resource_kind = 'disk' and resource_id = 'd-old'", projectUuid));
        assertEquals(1, countRows("cloud_resource",
                "project_id = ? and resource_kind = 'disk' and resource_id = 'd-new'", projectUuid));
        String vpcName = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select name from cloud_resource where project_id = ? and resource_kind = 'vpc'"
                        + " and resource_id = 'vpc-1'", String.class, projectUuid));
        assertEquals("new-vpc", vpcName);

        // 空快照（无实例、空资源集合）不再触发清理：保留现有主机、快照与云资源
        String empty = "{"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"summary\":true},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[]}}";
        sendHostBatch(node, 3, cloudRecord("", "aliyun-cn-hangzhou-summary", empty));

        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(2, countRows("host_snapshot", "tenant_id = ? and host_id = ?", manager.tenantId(), hostId));
        assertEquals(1, countRows("cloud_resource",
                "project_id = ? and resource_kind = 'disk' and resource_id = 'd-new'", projectUuid));
        assertEquals(1, countRows("cloud_resource",
                "project_id = ? and resource_kind = 'vpc' and resource_id = 'vpc-1'", projectUuid));
    }

    @Test
    void cloudResyncRetainsImportedResourcesAndHostsWithUserData() throws Exception {
        Account manager = account("cloud-retain");
        String projectId = createProject(manager, "云同步保留项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-retain-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID projectUuid = UUID.fromString(projectId);

        String first = "{"
                + "\"system\":{\"hostname\":\"ecs-keep\",\"os_name\":\"CentOS\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-keep\"},"
                + "\"cloud_resources\":{\"disks\":[{\"id\":\"d-1\",\"name\":\"sys\"}],\"buckets\":[]}}";
        sendHostBatch(node, 1, cloudRecord("10.0.3.5", "ecs-keep", first));
        UUID hostId = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select id from host where project_id = ? and ip = '10.0.3.5'::inet", UUID.class, projectUuid));
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            jdbc.update("insert into assessment_override(id, tenant_id, host_id, field, old_value, new_value,"
                            + " reason, created_by) values (?, ?, ?, 'strategy', 'rehost', 'replatform', 'manual', ?)",
                    UUID.randomUUID(), manager.tenantId(), hostId, manager.userId());
            jdbc.update("insert into cloud_resource(id, tenant_id, project_id, provider, region, resource_kind,"
                            + " resource_id, name, payload, synced_at) values (?, ?, ?, 'aliyun', 'cn-hangzhou',"
                            + " 'bucket', 'imported-bucket', 'imported-bucket',"
                            + " '{\"source\":\"customer_import\",\"object_count\":5}'::jsonb, now())",
                    UUID.randomUUID(), manager.tenantId(), projectUuid);
            return null;
        });

        String second = "{"
                + "\"system\":{\"hostname\":\"ecs-keep\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-keep\"},"
                + "\"cloud_resources\":{\"disks\":[{\"id\":\"d-new\",\"name\":\"new\"}],"
                + "\"buckets\":[{\"name\":\"cloud-bucket\"}]}}";
        sendHostBatch(node, 2, cloudRecord("10.0.3.5", "ecs-keep", second));

        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(1, countRows("assessment_override", "tenant_id = ? and host_id = ?",
                manager.tenantId(), hostId));
        assertEquals(1, countRows("cloud_resource", "project_id = ? and resource_id = 'imported-bucket'", projectUuid));
        assertEquals(1, countRows("cloud_resource", "project_id = ? and resource_id = 'cloud-bucket'", projectUuid));
        assertEquals(0, countRows("cloud_resource", "project_id = ? and resource_id = 'd-1'", projectUuid));
        assertEquals(1, countRows("cloud_resource", "project_id = ? and resource_id = 'd-new'", projectUuid));
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC_RECONCILE'", projectUuid));
    }

    @Test
    void cloudResyncDeletesMissingHostsEvenWithAgentAndUserDataAndSuppressesLateAgentReports() throws Exception {
        Account manager = account("cloud-delete");
        String projectId = createProject(manager, "云同步删除主机项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-delete-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID projectUuid = UUID.fromString(projectId);

        String keepPayload = "{"
                + "\"system\":{\"hostname\":\"ecs-keep\",\"os_name\":\"CentOS\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-keep\"},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"vpc\"}]}}";
        String gonePayload = "{"
                + "\"system\":{\"hostname\":\"ecs-gone\",\"os_name\":\"CentOS\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-gone\"},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"vpc\"}]}}";
        NodeMessage first = NodeMessage.newBuilder().setSeq(1)
                .setHostBatch(HostBatch.newBuilder().setTaskId("")
                        .addHosts(cloudRecord("10.0.4.6", "ecs-keep", keepPayload))
                        .addHosts(cloudRecord("10.0.4.5", "ecs-gone", gonePayload)))
                .build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), first)));
        UUID goneHostId = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select id from host where project_id = ? and ip = '10.0.4.5'::inet",
                UUID.class, projectUuid));

        // Agent 上报合并到同一主机，形成 cloud_api + agent 混合来源，并补充评估/风险用户数据
        String agentPayload = "{\"system\":{\"hostname\":\"ecs-gone\"}}";
        HostRecord agentRecord = HostRecord.newBuilder().setIp("10.0.4.5").setHostname("ecs-gone")
                .setSource("agent").setPayloadJson(ByteString.copyFromUtf8(agentPayload))
                .setCollectedAt(Instant.now().getEpochSecond()).build();
        NodeMessage agentMsg = NodeMessage.newBuilder().setSeq(2)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(agentRecord)).build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), agentMsg)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select count(*) from host where id = ? and 'agent' = any(sources) and 'cloud_api' = any(sources)",
                Integer.class, goneHostId)));
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            jdbc.update("insert into assessment_override(id, tenant_id, host_id, field, old_value, new_value,"
                            + " reason, created_by) values (?, ?, ?, 'strategy', 'rehost', 'replatform', 'manual', ?)",
                    UUID.randomUUID(), manager.tenantId(), goneHostId, manager.userId());
            jdbc.update("insert into risk(id, tenant_id, project_id, level, type, target_type, target_id, status)"
                            + " values (?, ?, ?, 'high', 'port', 'host', ?, 'open')",
                    UUID.randomUUID(), manager.tenantId(), projectUuid, goneHostId);
            return null;
        });

        // 再次同步只返回 i-keep：i-gone 即使含 agent 来源与用户数据也必须连同关联数据一并删除
        sendHostBatch(node, 3, cloudRecord("10.0.4.6", "ecs-keep", keepPayload));
        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(0, countRows("host", "project_id = ? and ip = '10.0.4.5'::inet", projectUuid));
        assertEquals(0, countRows("assessment_override", "tenant_id = ? and host_id = ?",
                manager.tenantId(), goneHostId));
        assertEquals(0, countRows("risk", "tenant_id = ? and target_id = ?", manager.tenantId(), goneHostId));
        assertEquals(1, countRows("host_deletion_tombstone",
                "tenant_id = ? and identifier = ?", manager.tenantId(), "ip:10.0.4.5"));
        TenantContext.callAs(manager.tenantId().toString(), null, () -> {
            jdbc.update("update host_deletion_tombstone set expires_at = now() + interval '1 hour'"
                            + " where tenant_id = ? and identifier = ?",
                    manager.tenantId(), "ip:10.0.4.5");
            return null;
        });

        // 残留 Agent 上报命中删除墓碑，不得把已删除主机重新创建为仅 Agent 主机，并滑动续期墓碑
        NodeMessage lateAgent = NodeMessage.newBuilder().setSeq(4)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(agentRecord)).build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), lateAgent)));
        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        assertEquals(0, countRows("host", "project_id = ? and ip = '10.0.4.5'::inet", projectUuid));
        assertEquals(1, countRows("host_deletion_tombstone",
                "tenant_id = ? and identifier = ? and expires_at > now() + interval '6 days'",
                manager.tenantId(), "ip:10.0.4.5"));

        // 云实例重新出现：云 API 同步重建主机并清除墓碑，后续 Agent 上报正常合并
        sendHostBatch(node, 5, cloudRecord("10.0.4.5", "ecs-gone", gonePayload));
        assertEquals(0, countRows("host_deletion_tombstone",
                "tenant_id = ? and identifier = ?", manager.tenantId(), "ip:10.0.4.5"));
        NodeMessage restoredAgent = NodeMessage.newBuilder().setSeq(6)
                .setHostBatch(HostBatch.newBuilder().setTaskId("").addHosts(agentRecord)).build();
        assertTrue(TenantContext.callAs(manager.tenantId().toString(), nodeId,
                () -> nodeRegistry.accept(node.record(), restoredAgent)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForObject(
                "select count(*) from host where project_id = ? and ip = '10.0.4.5'::inet"
                        + " and 'agent' = any(sources) and 'cloud_api' = any(sources)",
                Integer.class, projectUuid)));
    }

    @Test
    void cloudResyncDeletesHostEvenWhenOlderSnapshotFromOtherScopeExists() throws Exception {
        Account manager = account("cloud-multi-scope");
        String projectId = createProject(manager, "云同步多范围项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-multi-scope-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        UUID projectUuid = UUID.fromString(projectId);

        String aliyunPayload = "{"
                + "\"system\":{\"hostname\":\"multi-host\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-old\"},"
                + "\"cloud_resources\":{\"disks\":[]}}";
        String awsPayload = "{"
                + "\"system\":{\"hostname\":\"multi-host\"},"
                + "\"cloud\":{\"provider\":\"aws\",\"region\":\"us-east-1\",\"instance_id\":\"i-aws\"},"
                + "\"cloud_resources\":{\"disks\":[]}}";
        sendHostBatch(node, 1, cloudRecord("10.0.6.5", "multi-host", aliyunPayload));
        // 同 IP 的 AWS 实例合并到同一主机，追加更新的 aws 快照
        sendHostBatch(node, 2, cloudRecord("10.0.6.5", "multi-host", awsPayload));
        assertEquals(1, countRows("host", "project_id = ? and ip = '10.0.6.5'::inet", projectUuid));

        // 阿里云再次同步已无 i-old：最新快照属于 AWS 范围，主机保留
        String aliyunKeepPayload = "{"
                + "\"system\":{\"hostname\":\"keep-host\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-keep\"},"
                + "\"cloud_resources\":{\"disks\":[]}}";
        sendHostBatch(node, 3, cloudRecord("10.0.6.6", "keep-host", aliyunKeepPayload));
        assertEquals(1, countRows("host", "project_id = ? and ip = '10.0.6.5'::inet", projectUuid));

        // AWS 再次同步已无 i-aws：最新快照在当前范围，即使存在阿里云历史快照也必须删除
        String awsKeepPayload = "{"
                + "\"system\":{\"hostname\":\"aws-keep\"},"
                + "\"cloud\":{\"provider\":\"aws\",\"region\":\"us-east-1\",\"instance_id\":\"i-aws-keep\"},"
                + "\"cloud_resources\":{\"disks\":[]}}";
        sendHostBatch(node, 4, cloudRecord("10.0.6.7", "aws-keep", awsKeepPayload));
        assertEquals(0, countRows("host", "project_id = ? and ip = '10.0.6.5'::inet", projectUuid));
        assertEquals(1, countRows("host", "project_id = ? and ip = '10.0.6.6'::inet", projectUuid));
        assertEquals(1, countRows("host", "project_id = ? and ip = '10.0.6.7'::inet", projectUuid));
    }

    @Test
    void huaweiSyncTriggerAndIngestReusesCloudFramework() throws Exception {
        Account manager = account("huawei-sync");
        String projectId = createProject(manager, "华为云同步项目");
        Account engineer = member(manager, projectId, "ENGINEER", "huawei-sync-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "hw-ro", "cloud_ak_sk", "HW-AK-MARKER", "HW-SK-MARKER");
        UUID projectUuid = UUID.fromString(projectId);

        ResponseEntity<JsonNode> triggered = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/cloud-sync",
                engineer.token(), triggerBody(nodeId, "huawei", List.of("cn-north-4"), "hw-ro", 14));
        assertEquals(HttpStatus.OK, triggered.getStatusCode(), String.valueOf(triggered.getBody()));
        JsonNode taskData = triggered.getBody().path("data");
        assertEquals("cloud_api", taskData.path("method").asText());
        assertEquals(List.of("huawei:cn-north-4"), textList(taskData.path("targets")));
        assertEquals(1, node.receivedTasks.size());
        assertEquals(List.of("huawei:cn-north-4"), node.receivedTasks.get(0).getTargetsList());
        assertEquals(List.of("cloud_resources", "metrics"), node.receivedTasks.get(0).getItemsList());
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'", projectUuid));

        String payload = "{"
                + "\"system\":{\"hostname\":\"hw-app-1\",\"os_name\":\"EulerOS 2.0\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"huawei\",\"region\":\"cn-north-4\",\"instance_id\":\"s-1\"},"
                + "\"cloud_resources\":{"
                + "  \"disks\":[{\"id\":\"vol-1\",\"name\":\"data\"}],"
                + "  \"buckets\":[{\"name\":\"obs-hw-bucket\",\"object_count\":20,\"size_bytes\":2048}]"
                + "},"
                + "\"supplements\":[{\"item\":\"内存/磁盘使用率监控\",\"reason\":\"Telescope Agent 未安装\","
                + "\"fallback\":\"host_collect\"}]"
                + "}";
        sendHostBatch(node, 1, cloudRecord("10.20.0.10", "hw-app-1", payload));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select hostname, os_name, vcpu, sources from host where project_id = ? and ip = '10.20.0.10'::inet",
                projectUuid));
        assertEquals("hw-app-1", host.get("hostname"));
        assertEquals("EulerOS 2.0", host.get("os_name"));
        assertEquals(4, host.get("vcpu"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));

        assertEquals(2, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_resource", "project_id = ? and provider = 'huawei'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement",
                        "project_id = ? and provider = 'huawei' and fallback = 'host_collect'", projectUuid)));

        ResponseEntity<JsonNode> resources = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-resources?provider=huawei&resourceKind=bucket",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, resources.getStatusCode(), String.valueOf(resources.getBody()));
        assertEquals(1, resources.getBody().path("data").size());
        assertEquals("obs-hw-bucket", resources.getBody().path("data").get(0).path("resourceId").asText());

        ResponseEntity<JsonNode> supplements = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-supplements?provider=huawei", engineer.token(), null);
        assertEquals(HttpStatus.OK, supplements.getStatusCode(), String.valueOf(supplements.getBody()));
        assertEquals(1, supplements.getBody().path("data").size());
        assertEquals("host_collect", supplements.getBody().path("data").get(0).path("fallback").asText());
        assertTrue(supplements.getBody().path("data").get(0).path("reason").asText().contains("Telescope"));
    }

    @Test
    void tencentSyncTriggerAndIngestReusesCloudFramework() throws Exception {
        Account manager = account("tencent-sync");
        String projectId = createProject(manager, "腾讯云同步项目");
        Account engineer = member(manager, projectId, "ENGINEER", "tencent-sync-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "tc-ro", "cloud_ak_sk", "AKID-TC-MARKER", "TC-SK-MARKER");
        UUID projectUuid = UUID.fromString(projectId);

        ResponseEntity<JsonNode> triggered = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/cloud-sync",
                engineer.token(), triggerBody(nodeId, "tencent", List.of("ap-guangzhou"), "tc-ro", 14));
        assertEquals(HttpStatus.OK, triggered.getStatusCode(), String.valueOf(triggered.getBody()));
        JsonNode taskData = triggered.getBody().path("data");
        assertEquals("cloud_api", taskData.path("method").asText());
        assertEquals(List.of("tencent:ap-guangzhou"), textList(taskData.path("targets")));
        assertEquals(1, node.receivedTasks.size());
        assertEquals(List.of("tencent:ap-guangzhou"), node.receivedTasks.get(0).getTargetsList());
        assertEquals(List.of("cloud_resources", "metrics"), node.receivedTasks.get(0).getItemsList());
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'", projectUuid));

        String payload = "{"
                + "\"system\":{\"hostname\":\"tc-web-1\",\"os_name\":\"TencentOS Server 3.1\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"tencent\",\"region\":\"ap-guangzhou\",\"instance_id\":\"ins-tc-1\"},"
                + "\"cloud_resources\":{"
                + "  \"disks\":[{\"id\":\"disk-tc-1\",\"name\":\"sys\"}],"
                + "  \"buckets\":[{\"name\":\"cos-tc-bucket-1250000\",\"notes\":[\"COS 无直接获取桶大小 API\"]}]"
                + "},"
                + "\"supplements\":["
                + "  {\"item\":\"对象存储桶对象数、容量、存储类型\",\"reason\":\"COS 无直接获取桶大小的 API\","
                + "\"fallback\":\"customer_import\"},"
                + "  {\"item\":\"内存/磁盘使用率监控\",\"reason\":\"MemUsage/CvmDiskUsage 依赖 CVM 监控组件\","
                + "\"fallback\":\"host_collect\"}"
                + "]}";
        sendHostBatch(node, 1, cloudRecord("10.30.0.5", "tc-web-1", payload));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select hostname, os_name, vcpu, sources from host where project_id = ? and ip = '10.30.0.5'::inet",
                projectUuid));
        assertEquals("tc-web-1", host.get("hostname"));
        assertEquals("TencentOS Server 3.1", host.get("os_name"));
        assertEquals(4, host.get("vcpu"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));

        assertEquals(2, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_resource", "project_id = ? and provider = 'tencent'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement",
                        "project_id = ? and provider = 'tencent' and fallback = 'customer_import'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement",
                        "project_id = ? and provider = 'tencent' and fallback = 'host_collect'", projectUuid)));

        ResponseEntity<JsonNode> resources = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-resources?provider=tencent&resourceKind=bucket",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, resources.getStatusCode(), String.valueOf(resources.getBody()));
        assertEquals(1, resources.getBody().path("data").size());
        assertEquals("cos-tc-bucket-1250000", resources.getBody().path("data").get(0).path("resourceId").asText());

        ResponseEntity<JsonNode> supplements = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-supplements?provider=tencent", engineer.token(), null);
        assertEquals(HttpStatus.OK, supplements.getStatusCode(), String.valueOf(supplements.getBody()));
        assertEquals(2, supplements.getBody().path("data").size());
    }

    @Test
    void ctyunSyncTriggerAndIngestReusesCloudFramework() throws Exception {
        Account manager = account("ctyun-sync");
        String projectId = createProject(manager, "天翼云同步项目");
        Account engineer = member(manager, projectId, "ENGINEER", "ctyun-sync-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "ct-ro", "cloud_ak_sk", "CT-AK-MARKER", "CT-SK-MARKER");
        UUID projectUuid = UUID.fromString(projectId);

        ResponseEntity<JsonNode> triggered = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/cloud-sync",
                engineer.token(), triggerBody(nodeId, "ctyun", List.of("200000001790"), "ct-ro", 14));
        assertEquals(HttpStatus.OK, triggered.getStatusCode(), String.valueOf(triggered.getBody()));
        JsonNode taskData = triggered.getBody().path("data");
        assertEquals("cloud_api", taskData.path("method").asText());
        assertEquals(List.of("ctyun:200000001790"), textList(taskData.path("targets")));
        assertEquals(1, node.receivedTasks.size());
        assertEquals(List.of("ctyun:200000001790"), node.receivedTasks.get(0).getTargetsList());
        assertEquals(List.of("cloud_resources", "metrics"), node.receivedTasks.get(0).getItemsList());
        assertEquals(1, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'", projectUuid));

        String payload = "{"
                + "\"system\":{\"hostname\":\"ct-app-1\",\"os_name\":\"CentOS 7.9\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"ctyun\",\"region\":\"200000001790\",\"instance_id\":\"ct-ecs-1\"},"
                + "\"cloud_resources\":{"
                + "  \"disks\":[{\"id\":\"disk-ct-1\",\"name\":\"data\"}],"
                + "  \"vpcs\":[{\"id\":\"vpc-ct-1\",\"name\":\"ct-vpc\"}]"
                + "},"
                + "\"supplements\":["
                + "  {\"item\":\"对象存储桶对象数、容量\",\"reason\":\"ZOS 对象数/容量接口未确认\","
                + "\"fallback\":\"customer_import\"},"
                + "  {\"item\":\"内存/磁盘使用率监控\",\"reason\":\"依赖 UVP VMTools 或监控 Agent\","
                + "\"fallback\":\"host_collect\"}"
                + "]}";
        sendHostBatch(node, 1, cloudRecord("10.40.0.10", "ct-app-1", payload));

        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select hostname, os_name, vcpu, sources from host where project_id = ? and ip = '10.40.0.10'::inet",
                projectUuid));
        assertEquals("ct-app-1", host.get("hostname"));
        assertEquals("CentOS 7.9", host.get("os_name"));
        assertEquals(4, host.get("vcpu"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));

        assertEquals(2, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_resource", "project_id = ? and provider = 'ctyun'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement",
                        "project_id = ? and provider = 'ctyun' and fallback = 'customer_import'", projectUuid)));
        assertEquals(1, TenantContext.callAs(manager.tenantId().toString(), null,
                () -> countRows("cloud_sync_supplement",
                        "project_id = ? and provider = 'ctyun' and fallback = 'host_collect'", projectUuid)));

        ResponseEntity<JsonNode> resources = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-resources?provider=ctyun&resourceKind=disk",
                engineer.token(), null);
        assertEquals(HttpStatus.OK, resources.getStatusCode(), String.valueOf(resources.getBody()));
        assertEquals(1, resources.getBody().path("data").size());
        assertEquals("disk-ct-1", resources.getBody().path("data").get(0).path("resourceId").asText());

        ResponseEntity<JsonNode> supplements = call(HttpMethod.GET,
                "/api/v1/projects/" + projectId + "/cloud-supplements?provider=ctyun", engineer.token(), null);
        assertEquals(HttpStatus.OK, supplements.getStatusCode(), String.valueOf(supplements.getBody()));
        assertEquals(2, supplements.getBody().path("data").size());
    }

    @Test
    void resyncCompletedCloudTaskPreservesScopeAndValidatesSource() throws Exception {
        Account manager = account("cloud-resync");
        String projectId = createProject(manager, "云再次同步项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-resync-engineer");
        Account architect = member(manager, projectId, "ARCHITECT", "cloud-resync-architect");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "ali-ro", "cloud_ak_sk", AK_MARKER, SK_MARKER);
        UUID projectUuid = UUID.fromString(projectId);
        String tenant = manager.tenantId().toString();
        String path = "/api/v1/projects/" + projectId + "/cloud-sync";
        List<String> regions = List.of("cn-hangzhou", "cn-beijing");

        ResponseEntity<JsonNode> first = call(HttpMethod.POST, path, engineer.token(),
                triggerBody(nodeId, "aliyun", regions, "ali-ro", 30));
        assertEquals(HttpStatus.OK, first.getStatusCode(), String.valueOf(first.getBody()));
        String sourceTaskId = first.getBody().path("data").path("id").asText();
        Map<String, Object> body = triggerBody(nodeId, "aliyun", regions, "ali-ro", 30);
        body.put("sourceTaskId", sourceTaskId);

        // 未完成的原任务不可再次同步；原任务不存在返回 40401
        assertEquals(40901, call(HttpMethod.POST, path, engineer.token(), body).getBody().path("code").asInt());
        Map<String, Object> unknown = triggerBody(nodeId, "aliyun", regions, "ali-ro", 30);
        unknown.put("sourceTaskId", UUID.randomUUID().toString());
        assertEquals(40401, call(HttpMethod.POST, path, engineer.token(), unknown).getBody().path("code").asInt());

        // 完成原任务（无失败目标）
        TenantContext.callAs(tenant, null, () -> jdbc.update(
                "update collect_task set status = 'completed', percent = 100 where id = ?",
                UUID.fromString(sourceTaskId)));

        // 范围不一致拒绝：地域子集、性能周期不同
        Map<String, Object> scopeMismatch = triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 30);
        scopeMismatch.put("sourceTaskId", sourceTaskId);
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(), scopeMismatch).getBody().path("code").asInt());
        Map<String, Object> perfMismatch = triggerBody(nodeId, "aliyun", regions, "ali-ro", 14);
        perfMismatch.put("sourceTaskId", sourceTaskId);
        assertEquals(40001, call(HttpMethod.POST, path, engineer.token(), perfMismatch).getBody().path("code").asInt());

        // 权限：仅 TASK（交付工程师）
        assertEquals(40301, call(HttpMethod.POST, path, architect.token(), body).getBody().path("code").asInt());

        // 成功再次同步：新任务沿用范围，原任务保持完成，凭据版本绑定，审计记录原任务
        ResponseEntity<JsonNode> repeat = call(HttpMethod.POST, path, engineer.token(), body);
        assertEquals(HttpStatus.OK, repeat.getStatusCode(), String.valueOf(repeat.getBody()));
        JsonNode repeatData = repeat.getBody().path("data");
        String repeatId = repeatData.path("id").asText();
        assertNotEquals(sourceTaskId, repeatId);
        assertEquals(textList(first.getBody().path("data").path("targets")), textList(repeatData.path("targets")));
        assertEquals("pending", repeatData.path("status").asText());
        assertEquals(2, node.receivedTasks.size());
        assertEquals(30, node.receivedTasks.get(1).getPerfDays());
        assertEquals("completed", TenantContext.callAs(tenant, null, () -> jdbc.queryForObject(
                "select status from collect_task where id = ?", String.class, UUID.fromString(sourceTaskId))));
        assertEquals(2, countRows("collect_task", "project_id = ?", projectUuid));
        assertEquals(2, countRows("audit_log", "project_id = ? and action = 'CLOUD_SYNC'", projectUuid));
        String options = TenantContext.callAs(tenant, null, () -> jdbc.queryForObject(
                "select options::text from collect_task where id = ?", String.class, UUID.fromString(repeatId)));
        assertTrue(options.contains("\"credentialVersions\""), "再次同步绑定所选凭据版本");
        String auditDetail = TenantContext.callAs(tenant, null, () -> jdbc.queryForObject(
                "select detail::text from audit_log where project_id = ? and action = 'CLOUD_SYNC' and target = ?",
                String.class, projectUuid, repeatId));
        assertTrue(auditDetail.contains(sourceTaskId), "审计记录原任务 ID");

        // 有失败目标的已完成任务不可再次同步
        TenantContext.callAs(tenant, null, () -> jdbc.update(
                "update collect_task set failures = '[{\"target\":\"aliyun:cn-beijing\",\"reason\":\"x\"}]'::jsonb"
                        + " where id = ?", UUID.fromString(sourceTaskId)));
        assertEquals(40901, call(HttpMethod.POST, path, engineer.token(), body).getBody().path("code").asInt());
    }

    @Test
    void publicIpCollectionMergesIntoCloudSyncedHost() throws Exception {
        Account manager = account("cloud-public-ip");
        String projectId = createProject(manager, "公网合并项目");
        Account engineer = member(manager, projectId, "ENGINEER", "cloud-public-ip-engineer");
        String nodeId = registerNode(projectId, engineer);
        FakeNode node = new FakeNode(manager.tenantId(), UUID.fromString(projectId), nodeId);
        node.connect();
        saveCredential(projectId, engineer, nodeId, "ali-ro", "cloud_ak_sk", AK_MARKER, SK_MARKER);
        UUID projectUuid = UUID.fromString(projectId);

        ResponseEntity<JsonNode> triggered = call(HttpMethod.POST, "/api/v1/projects/" + projectId + "/cloud-sync",
                engineer.token(), triggerBody(nodeId, "aliyun", List.of("cn-hangzhou"), "ali-ro", 14));
        assertEquals(HttpStatus.OK, triggered.getStatusCode(), String.valueOf(triggered.getBody()));

        String payload = "{\"system\":{\"hostname\":\"ecs-pub\",\"os_name\":\"Alibaba Cloud Linux\"},"
                + "\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-pub\","
                + "\"public_ips\":[\"47.1.2.3\"]}}";
        sendHostBatch(node, 1, cloudRecord("10.50.0.10", "ecs-pub", payload));

        // 公网 IP 的 SSH 采集 → 合并到云同步主机，私网 IP 保持身份，字段按优先级取主机内采集值
        HostRecord ssh = HostRecord.newBuilder().setIp("47.1.2.3").setHostname("ecs-pub").setSource("ssh")
                .setPayloadJson(ByteString.copyFromUtf8("{\"system\":{\"hostname\":\"ecs-pub\",\"os_name\":\"Ubuntu\","
                        + "\"os_version\":\"22.04\"},\"resources\":{\"vcpu\":8,\"mem_bytes\":17179869184}}"))
                .setCollectedAt(Instant.now().getEpochSecond()).build();
        sendHostBatch(node, 2, ssh);

        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        Map<String, Object> host = TenantContext.callAs(manager.tenantId().toString(), null, () -> jdbc.queryForMap(
                "select host(ip) as ip, sources::text as sources, public_ips::text as public_ips, os_name, vcpu"
                        + " from host where project_id = ?", projectUuid));
        assertEquals("10.50.0.10", host.get("ip"));
        assertTrue(String.valueOf(host.get("sources")).contains("ssh"));
        assertTrue(String.valueOf(host.get("sources")).contains("cloud_api"));
        assertEquals("{47.1.2.3}", host.get("public_ips"));
        assertEquals("Ubuntu", host.get("os_name"));
        assertEquals(8, host.get("vcpu"));

        JsonNode item = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/hosts?keyword=10.50.0.10",
                engineer.token(), null).getBody().path("data").path("items").get(0);
        assertEquals(List.of("47.1.2.3"), textList(item.path("publicIps")));

        // 后续云同步仍按 instance_id 更新同一主机并整体刷新公网地址（换绑）
        sendHostBatch(node, 3, cloudRecord("10.50.0.10", "ecs-pub", payload.replace("47.1.2.3", "47.9.9.9")));
        assertEquals(1, countRows("host", "project_id = ?", projectUuid));
        JsonNode after = call(HttpMethod.GET, "/api/v1/projects/" + projectId + "/hosts?keyword=10.50.0.10",
                engineer.token(), null).getBody().path("data").path("items").get(0);
        assertEquals(List.of("47.9.9.9"), textList(after.path("publicIps")));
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
}
