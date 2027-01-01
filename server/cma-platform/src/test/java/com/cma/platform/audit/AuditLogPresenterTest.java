package com.cma.platform.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 审计日志展示投影：名称解析、对象解析、详情摘要与批量查询次数 */
class AuditLogPresenterTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-16T00:00:00Z");

    private final ObjectMapper mapper = new ObjectMapper();

    private final class CountingDirectory implements AuditDirectory {
        final AtomicInteger calls = new AtomicInteger();
        final Map<UUID, String> users = Map.of(ALICE, "张三", BOB, "李四");
        final Map<UUID, String> nodes = Map.of(NODE, "采集节点一");
        final Map<UUID, String> tasks = Map.of(TASK, "首批采集");
        final Map<UUID, String> hosts = Map.of(HOST, "app-01");

        @Override
        public Map<UUID, String> userNames(UUID tenantId, Collection<UUID> userIds) {
            calls.incrementAndGet();
            return filter(users, userIds);
        }

        @Override
        public Map<UUID, String> nodeNames(UUID tenantId, Collection<UUID> nodeIds) {
            calls.incrementAndGet();
            return filter(nodes, nodeIds);
        }

        @Override
        public Map<UUID, String> taskNames(UUID tenantId, UUID projectId, Collection<UUID> taskIds) {
            calls.incrementAndGet();
            return filter(tasks, taskIds);
        }

        @Override
        public Map<UUID, String> hostNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds) {
            calls.incrementAndGet();
            return filter(hosts, hostIds);
        }

        private Map<UUID, String> filter(Map<UUID, String> source, Collection<UUID> ids) {
            Map<UUID, String> out = new HashMap<>();
            for (UUID id : ids) {
                if (source.containsKey(id)) {
                    out.put(id, source.get(id));
                }
            }
            return out;
        }
    }

    private AuditLogEntry entry(String actor, String action, String target, String detailJson) throws Exception {
        JsonNode detail = detailJson == null ? null : mapper.readTree(detailJson);
        return new AuditLogEntry(UUID.randomUUID(), PROJECT, actor, action, target, detail, AT);
    }

    @Test
    void projectsUserNodeTaskAndHostNamesInOneBatch() throws Exception {
        CountingDirectory directory = new CountingDirectory();
        AuditLogPresenter presenter = new AuditLogPresenter(directory);
        List<AuditLogEntry> entries = List.of(
                entry(ALICE.toString(), AuditActions.MEMBER_ROLE_CHANGE, BOB.toString(),
                        "{\"from\":[\"ENGINEER\"],\"to\":[\"ARCHITECT\",\"PM\"]}"),
                entry(NODE.toString(), AuditActions.CLOUD_SYNC_RECONCILE, "aliyun:cn-hangzhou",
                        "{\"taskId\":\"" + TASK + "\",\"deletedHosts\":2,\"retainedHosts\":1,\"deletedResources\":3}"),
                entry(ALICE.toString(), AuditActions.AGENT_CONTROL, HOST.toString(),
                        "{\"hostId\":\"" + HOST + "\",\"hostIp\":\"10.0.0.5\",\"action\":\"stop\"}"),
                entry(UUID.randomUUID().toString(), AuditActions.PROJECT_CREATE, "项目,一",
                        "{\"customer\":\"客户\",\"clouds\":[\"aliyun\",\"huawei\"]}"));

        List<AuditLogRecord> records = presenter.present(TENANT, PROJECT, entries);

        assertEquals(4, directory.calls.get(), "每类名称每页只批量查询一次");
        AuditLogRecord role = records.get(0);
        assertEquals("张三", role.actorLabel());
        assertEquals("李四", role.targetLabel());
        assertEquals("变更角色", role.actionLabel());
        assertEquals("角色：交付工程师 → 迁移架构师、项目经理", role.detailSummary());
        assertEquals(ALICE.toString(), role.actor(), "原始字段保持不变用于追溯");

        AuditLogRecord reconcile = records.get(1);
        assertEquals("节点 采集节点一", reconcile.actorLabel());
        assertEquals("阿里云 · 杭州", reconcile.targetLabel());
        assertEquals("任务：首批采集；删除主机 2 台；保留主机 1 台；删除资源 3 项", reconcile.detailSummary());

        AuditLogRecord control = records.get(2);
        assertEquals("主机 app-01", control.targetLabel());
        assertEquals("操作：停止采集；主机 IP：10.0.0.5", control.detailSummary());

        AuditLogRecord unknownActor = records.get(3);
        assertEquals("未知操作人", unknownActor.actorLabel());
        assertFalse(unknownActor.actorLabel().contains(entries.get(3).actor().substring(0, 8)));
        assertEquals("客户：客户；目标云：阿里云、华为云", unknownActor.detailSummary());
    }

    @Test
    void cloudSyncResyncProjectsSourceTaskNameWithoutRawIds() throws Exception {
        AuditLogPresenter presenter = new AuditLogPresenter(new CountingDirectory());
        List<AuditLogRecord> records = presenter.present(TENANT, PROJECT, List.of(
                entry(ALICE.toString(), AuditActions.CLOUD_SYNC, TASK.toString(),
                        "{\"provider\":\"aliyun\",\"regions\":\"cn-hangzhou\",\"perfDays\":14,\"nodeId\":\"" + NODE
                                + "\",\"sourceTaskId\":\"" + TASK + "\"}"),
                entry(ALICE.toString(), AuditActions.CLOUD_SYNC, TASK.toString(),
                        "{\"provider\":\"aliyun\",\"regions\":\"cn-hangzhou\",\"perfDays\":14,\"nodeId\":\"" + NODE
                                + "\"}")));
        assertEquals("地域：阿里云 · 杭州；性能周期：14 天；采集节点：采集节点一；原任务：首批采集",
                records.get(0).detailSummary());
        assertEquals("地域：阿里云 · 杭州；性能周期：14 天；采集节点：采集节点一",
                records.get(1).detailSummary());
        assertFalse(records.get(0).detailSummary().contains(TASK.toString()));
    }

    @Test
    void cloudRegionLabelsAreSharedByAuditAndCsv() throws Exception {
        AuditLogPresenter presenter = new AuditLogPresenter(new CountingDirectory());
        List<AuditLogRecord> records = presenter.present(TENANT, PROJECT, List.of(
                entry(ALICE.toString(), AuditActions.CLOUD_SYNC, TASK.toString(),
                        "{\"provider\":\"huawei\",\"regions\":\"huawei:ap-southeast-1,huawei:cn-north-4,other\"}"),
                entry(NODE.toString(), AuditActions.CLOUD_SYNC_RECONCILE, "ctyun:200000002401", "{}")));
        assertTrue(records.get(0).detailSummary().contains("华为云 · 香港、华为云 · 北京四、华为云 · other"));
        assertEquals("天翼云 · 长沙42", records.get(1).targetLabel());
        assertEquals("ctyun:200000002401", records.get(1).target());
        String csv = AuditQueryService.toCsv(records);
        assertTrue(csv.contains("天翼云 · 长沙42"));
        assertTrue(csv.contains("华为云 · 北京四"));
        assertFalse(csv.contains("200000002401"));
    }

    @Test
    void neverFallsBackToRawIdentifiers() throws Exception {
        AuditLogPresenter presenter = new AuditLogPresenter(new CountingDirectory());
        UUID deletedUser = UUID.randomUUID();
        List<AuditLogRecord> records = presenter.present(TENANT, PROJECT, List.of(
                entry(deletedUser.toString(), AuditActions.MEMBER_REMOVE, deletedUser.toString(),
                        "{\"roles\":[\"ENGINEER\"]}"),
                entry(ALICE.toString(), AuditActions.CREDENTIAL_USE, "prod-ssh",
                        "{\"action\":\"delete\",\"nodeId\":\"" + UUID.randomUUID()
                                + "\",\"type\":\"ssh_key\",\"result\":\"failed\"}")));

        AuditLogRecord removedMember = records.get(0);
        assertEquals("未知操作人", removedMember.actorLabel());
        assertEquals("已移除成员", removedMember.targetLabel());
        assertEquals("原角色：交付工程师", removedMember.detailSummary());

        AuditLogRecord credential = records.get(1);
        assertEquals("prod-ssh", credential.targetLabel());
        assertEquals("凭据删除失败", credential.detailSummary());
        assertTrue(records.stream().noneMatch(r -> r.actorLabel().equals(deletedUser.toString())));
    }

    @Test
    void projectsAccountAndCloudSyncDetails() throws Exception {
        AuditLogPresenter presenter = new AuditLogPresenter(new CountingDirectory());
        List<AuditLogRecord> records = presenter.present(TENANT, PROJECT, List.of(
                entry(ALICE.toString(), AuditActions.COLLECT_COMMAND, "10.0.0.5",
                        "{\"command\":\"ss -tunap\",\"result\":\"ok\",\"nodeId\":\"" + NODE + "\",\"taskId\":\""
                                + TASK + "\"}"),
                entry(ALICE.toString(), AuditActions.COLLECT_TASK_RETRY, TASK.toString(),
                        "{\"retryOf\":\"" + TASK + "\",\"targetCount\":2,\"credentialChanged\":true}"),
                entry(ALICE.toString(), AuditActions.SAMPLING_FAILED, UUID.randomUUID().toString(),
                        "{\"hostId\":\"" + HOST + "\",\"reason\":\"credential_invalid\"}")));

        assertEquals("执行采集命令", records.get(0).actionLabel());
        assertEquals("命令：ss -tunap；结果：成功；节点：采集节点一；任务：首批采集",
                records.get(0).detailSummary());
        assertEquals("首批采集", records.get(1).targetLabel());
        assertEquals("原任务：首批采集；重试目标 2 台；已更换凭据", records.get(1).detailSummary());
        assertEquals("主机 app-01", records.get(2).targetLabel());
        assertEquals("主机：app-01；失败原因：凭据无效", records.get(2).detailSummary());
    }

    @Test
    void everyAuditActionHasChineseLabel() throws Exception {
        AuditLogPresenter presenter = new AuditLogPresenter(new CountingDirectory());
        for (Field field : AuditActions.class.getDeclaredFields()) {
            if (field.getType() != String.class || !Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            String action = (String) field.get(null);
            AuditLogRecord record = presenter.present(TENANT, PROJECT,
                    List.of(entry(ALICE.toString(), action, "x", null))).get(0);
            assertNotEquals("其他操作", record.actionLabel(), "missing label for " + field.getName());
            assertEquals(action, record.action());
        }
    }
}