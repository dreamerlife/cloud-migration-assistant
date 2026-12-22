package com.cma.it;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.discovery.app.CredentialService;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 真实 PostgreSQL 下验证采样授权、租户策略及别名并发占用，测试不连接客户主机。 */
class SamplingIT extends IntegrationTestBase {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private CollectTaskRepository tasks;
    @Autowired private CredentialRepository credentials;
    @Autowired private CredentialService service;
    @Autowired private PlatformTransactionManager transactions;

    private final UUID tenant = Ids.uuidv7();
    private final UUID project = Ids.uuidv7();
    private final UUID host = Ids.uuidv7();
    private final UUID actor = Ids.uuidv7();
    private final UUID node = Ids.uuidv7();

    @BeforeEach
    void setup() {
        TenantContext.set(tenant.toString(), actor.toString());
        jdbc.update("insert into tenant(id, name) values (?, 'sampling')", tenant);
        jdbc.update("insert into project(id, tenant_id, name, customer, clouds, start_date, end_date)"
                + " values (?, ?, 'sampling', 'it', '{}', current_date, current_date + 30)", project, tenant);
        jdbc.update("insert into node(id, tenant_id, project_id, mode, name) values (?, ?, ?, 'collect', 'node')",
                node, tenant, project);
        jdbc.update("insert into host(id, tenant_id, project_id, hostname) values (?, ?, ?, 'host')", host, tenant, project);
        for (String alias : List.of("primary", "jump")) {
            jdbc.update("insert into credential(tenant_id, project_id, node_id, alias, credential_type)"
                    + " values (?, ?, ?, ?, 'ssh_key')", tenant, project, node, alias);
        }
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private CollectTask task(boolean sampling) {
        var options = new CollectTaskOptions("primary", List.of(new CollectTaskJumpHost("gateway:22", "jump")),
                List.of(), 14, 50, sampling, Map.of());
        return new CollectTask(Ids.uuidv7(), tenant, project, node, "test", "ssh", List.of("host"), options,
                CollectTaskStatus.PENDING, 0, List.of(), actor, null, Instant.now(), Instant.now(), null, null);
    }

    private void addJob(UUID taskId) {
        jdbc.update("""
                insert into perf_sampling(id, tenant_id, project_id, task_id, node_id, host_id, target,
                    method, status, desired_status, revision, started_at, expires_at, issued_at, authorized_until)
                values (?, ?, ?, ?, ?, ?, 'host', 'ssh', 'running', 'running', 1,
                    now(), now() + interval '14 days', now(), now() + interval '90 minutes')
                """, Ids.uuidv7(), tenant, project, taskId, node, host);
    }

    private void complete(CollectTask task) {
        assertTrue(tasks.updateRuntime(task.withReported(CollectTaskStatus.COMPLETED, 100, List.of(), Instant.now())));
        assertFalse(tasks.updateRuntime(task.withCancelled(Instant.now())));
    }

    @Test
    void activeJobHoldsHostAndBothCredentialsUntilStopConfirmation() {
        var first = task(true);
        var second = task(true);
        tasks.insert(first);
        tasks.insert(second);
        addJob(first.id());
        complete(first);
        complete(second);
        var firstRead = tasks.find(tenant, project, first.id()).orElseThrow();
        assertEquals(CollectTaskStatus.COMPLETED, firstRead.status());
        assertEquals("running", firstRead.sampling().getStatus());
        assertEquals(1, firstRead.sampling().getTotal());
        assertEquals(1, tasks.findRecent(tenant, project, 10).stream()
                .mapToInt(task -> task.sampling().running()).sum());
        assertThrows(DuplicateKeyException.class, () -> addJob(second.id()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update perf_sampling set authorized_until = issued_at + interval '91 minutes' where task_id = ?",
                first.id()));
        jdbc.update("update perf_sampling set status='stopping', desired_status='stopped',"
                + " stop_reason='project_archived', revision=2 where task_id=?", first.id());
        assertThrows(DuplicateKeyException.class, () -> addJob(second.id()));
        for (String alias : List.of("primary", "jump")) {
            assertTrue(credentials.inUse(tenant, project, alias));
            assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                    () -> service.delete(tenant, project, actor, alias)).errorCode());
            assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                    () -> service.save(tenant, project, actor, alias, node, "ssh_key", "user", "fixture",
                            null, true)).errorCode());
        }
        jdbc.update("update perf_sampling set status='stopped' where task_id=?", first.id());
        assertFalse(credentials.inUse(tenant, project, "jump"));
        assertEquals(2, credentials.findByProject(tenant, project).size());
        jdbc.update("update collect_task set sampling_skips='[{\"reason\":\"agent_takeover\"}]' where id=?",
                first.id());
        var ended = tasks.findPage(tenant, project, 0, 10).stream()
                .filter(item -> item.id().equals(first.id())).findFirst().orElseThrow().sampling();
        assertEquals("stopped", ended.getStatus());
        assertEquals(1, ended.skipped());
        assertEquals(1, ended.getTotal());
        assertThrows(DuplicateKeyException.class, () -> addJob(first.id()));
        addJob(second.id());
    }

    @Test
    void serializesConcurrentUseOfAnAutoDeleteAlias() throws Exception {
        jdbc.update("update credential set auto_delete=true where project_id=? and alias='primary'", project);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = List.of(task(false), task(false)).stream().map(task -> pool.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    TenantContext.runAs(tenant.toString(), actor.toString(), () -> tasks.insert(task));
                    return 1;
                } catch (BizException conflict) {
                    assertEquals(ErrorCode.CONFLICT, conflict.errorCode());
                    return 0;
                }
            })).toList();
            gate.countDown();
            assertEquals(1, attempts.get(0).get(10, TimeUnit.SECONDS) + attempts.get(1).get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, tasks.count(tenant, project));
    }

    @Test
    void historicalTaskHasNoDeleteAuthorityAndOldVersionCannotClaimReplacement() {
        var task = task(false);
        tasks.insert(task);
        assertEquals("", tasks.find(tenant, project, task.id()).orElseThrow().options().credentialVersions().get("primary"));
        jdbc.update("update collect_task set options = options - 'samplingEnabled' - 'credentialVersions' where id=?",
                task.id());
        var historical = tasks.find(tenant, project, task.id()).orElseThrow();
        assertFalse(historical.options().samplingEnabled());
        assertTrue(historical.options().credentialVersions().isEmpty());
        complete(historical);
        var old = credentials.find(tenant, project, "primary").orElseThrow();
        jdbc.update("update credential set credential_version='replacement', auto_delete=true"
                + " where project_id=? and alias='primary'", project);
        assertThrows(BizException.class, () -> credentials.beginDelete(old));
        assertFalse(service.releaseAfterTask(tenant, project, actor, "primary", null));
        var current = credentials.find(tenant, project, "primary").orElseThrow();
        credentials.beginDelete(current);
        assertFalse(credentials.delete(old));
        assertThrows(BizException.class, () -> tasks.insert(task(false)));
        credentials.failDelete(current);
        assertEquals("failed", credentials.find(tenant, project, "primary").orElseThrow().cleanupStatus());
    }

    @Test
    void actualSamplingPolicyBlocksAnotherTenantWithoutSuperuserBypass() {
        var task = task(true);
        tasks.insert(task);
        addJob(task.id());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            jdbc.execute("create role sampling_probe nologin nosuperuser nobypassrls");
            jdbc.execute("grant select, update on perf_sampling to sampling_probe");
            jdbc.execute("set local role sampling_probe");
            String count = "select count(*) from perf_sampling where task_id = ?";
            assertEquals(1, jdbc.queryForObject(count, Integer.class, task.id()));
            jdbc.queryForObject("select set_config('app.tenant_id', ?, true)", String.class, Ids.uuidv7().toString());
            assertEquals(0, jdbc.queryForObject(count, Integer.class, task.id()));
            assertEquals(0, jdbc.update("update perf_sampling set revision=3 where task_id=?", task.id()));
            jdbc.queryForObject("select set_config('app.tenant_id', '', true)", String.class);
            assertEquals(0, jdbc.queryForObject(count, Integer.class, task.id()));
        });
    }
}
