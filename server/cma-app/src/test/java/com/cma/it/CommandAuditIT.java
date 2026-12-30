package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.cma.common.TenantContext;
import com.cma.node.v1.AuditBatch;
import com.cma.node.v1.AuditEntry;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.domain.NodeRecord;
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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2-02 采集命令审计（D-11）：节点经 AuditBatch 上报的命令写入 audit_log（COLLECT_COMMAND），
 * 操作人取任务发起人、时间为命令执行时间，并可通过审计接口按项目查询与导出；
 * 同一 (node_id, seq) 重复上报不产生重复审计。
 */
class CommandAuditIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Autowired
    private NodeRegistryService nodeRegistry;

    private record Account(UUID tenantId, UUID userId, String email, String token) {}

    private Account account(String label) {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String email = label + "-" + UUID.randomUUID() + "@example.com";
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + label);
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "用户-" + label, passwordVerifier.encode(PASSWORD));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", PASSWORD);
        ResponseEntity<JsonNode> res = rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders()), JsonNode.class);
        assertEquals(0, res.getBody().path("code").asInt(), String.valueOf(res.getBody()));
        return new Account(tenantId, userId, email, res.getBody().path("data").path("accessToken").asText());
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = jsonHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String createProject(Account manager) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "命令审计项目");
        body.put("customer", "客户");
        body.put("clouds", List.of("aliyun"));
        body.put("startDate", "2026-01-01");
        body.put("endDate", "2026-06-30");
        ResponseEntity<JsonNode> res = call(HttpMethod.POST, "/api/v1/projects", manager.token(), body);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        return res.getBody().path("data").path("id").asText();
    }

    @Test
    void auditBatchIsQueryableAndExportable() {
        Account manager = account("cmd-audit");
        String projectId = createProject(manager);
        UUID tenantId = manager.tenantId();
        UUID projectUuid = UUID.fromString(projectId);
        UUID nodeId = UUID.randomUUID();
        TenantContext.runAs(tenantId.toString(), manager.userId().toString(), () -> jdbc.update(
                "insert into node (id, tenant_id, project_id, mode, name, version, cert_expires_at, registered_at,"
                        + " last_seq) values (?, ?, ?, 'collect', '采集节点', '1.0.0', now() + interval '1 year',"
                        + " now(), 0)",
                nodeId, tenantId, projectUuid));
        NodeRecord node = new NodeRecord(nodeId, tenantId, projectUuid, "collect", "采集节点", "1.0.0", null, null,
                Instant.now(), null, 0, null);
        long ts = Instant.now().truncatedTo(ChronoUnit.SECONDS).getEpochSecond();
        String taskId = UUID.randomUUID().toString();
        String samplingId = UUID.randomUUID().toString();
        NodeMessage message = NodeMessage.newBuilder().setSeq(1)
                .setAuditBatch(AuditBatch.newBuilder()
                        .addItems(AuditEntry.newBuilder().setHost("10.0.0.5").setCommand("hostname")
                                .setTaskId(taskId).setSamplingId(samplingId)
                                .setOperator(manager.userId().toString()).setTs(ts).setResult("ok"))
                        .addItems(AuditEntry.newBuilder().setHost("10.0.0.5").setCommand("rm -rf /")
                                .setOperator(manager.userId().toString()).setTs(ts).setResult("denied")))
                .build();
        TenantContext.runAs(tenantId.toString(), manager.userId().toString(), () -> {
            assertTrue(nodeRegistry.accept(node, message), "首次序号入账");
            nodeRegistry.accept(node, message); // 重复序号不应重复写审计
        });

        String logsPath = "/api/v1/projects/" + projectId + "/audit-logs";
        ResponseEntity<JsonNode> query = call(HttpMethod.GET, logsPath + "?action=COLLECT_COMMAND",
                manager.token(), null);
        assertEquals(HttpStatus.OK, query.getStatusCode(), String.valueOf(query.getBody()));
        JsonNode items = query.getBody().path("data").path("items");
        assertEquals(2, items.size(), "同一序号只入账一次，两条命令各写一条审计");
        JsonNode denied = null;
        for (JsonNode item : items) {
            assertEquals("COLLECT_COMMAND", item.path("action").asText());
            assertEquals(manager.userId().toString(), item.path("actor").asText());
            assertEquals("10.0.0.5", item.path("target").asText());
            assertEquals(Instant.ofEpochSecond(ts).toString(), item.path("createdAt").asText());
            assertEquals(nodeId.toString(), item.path("detail").path("nodeId").asText());
            if ("hostname".equals(item.path("detail").path("command").asText())) {
                assertEquals(taskId, item.path("detail").path("taskId").asText());
                assertEquals(samplingId, item.path("detail").path("samplingId").asText());
            }
            if ("rm -rf /".equals(item.path("detail").path("command").asText())) {
                denied = item;
            }
        }
        assertTrue(denied != null, "应包含被拒绝命令的审计记录");
        assertEquals("denied", denied.path("detail").path("result").asText());

        ResponseEntity<String> export = rest.exchange(logsPath + "/export?action=COLLECT_COMMAND",
                HttpMethod.GET, new HttpEntity<>(jsonHeadersWithAuth(manager.token())), String.class);
        assertEquals(HttpStatus.OK, export.getStatusCode(), export.getBody());
        assertTrue(export.getBody().contains("执行采集命令"), export.getBody());
        assertTrue(export.getBody().contains("命令：hostname"), export.getBody());
        assertTrue(export.getBody().contains("结果：已拒绝"), export.getBody());
        assertFalse(export.getBody().contains(manager.userId().toString()), "导出不得展示账号标识");
    }

    private static HttpHeaders jsonHeadersWithAuth(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }
}
