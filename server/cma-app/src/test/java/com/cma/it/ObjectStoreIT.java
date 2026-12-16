package com.cma.it;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.platform.storage.ObjectStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * T1-07 文件存储（架构 5.4、ADR-08）：
 * 对象路径强制 {tenantId}/{projectId}/ 前缀，上传、下载、删除可用，跨租户与跨项目访问被拒绝。
 */
class ObjectStoreIT extends IntegrationTestBase {

    private static final byte[] DATA = "hello object store".getBytes(StandardCharsets.UTF_8);

    @Autowired
    private ObjectStore store;

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static void useTenant(UUID tenantId) {
        TenantContext.set(tenantId.toString(), UUID.randomUUID().toString());
    }

    private static ErrorCode codeOf(Runnable action) {
        return assertThrows(BizException.class, action::run).errorCode();
    }

    @Test
    void roundTripsObjectWithinProject() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        useTenant(tenantId);

        String path = store.put(projectId, "reports/2026-12-16/report.txt",
                new ByteArrayInputStream(DATA), DATA.length, "text/plain");

        assertEquals(tenantId + "/" + projectId + "/reports/2026-12-16/report.txt", path);
        try (InputStream in = store.get(projectId, path)) {
            assertEquals("hello object store", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }

        store.delete(projectId, path);

        assertEquals(ErrorCode.NOT_FOUND, codeOf(() -> store.get(projectId, path)), "删除后读取返回 40401");
        assertDoesNotThrow(() -> store.delete(projectId, path), "删除不存在的对象静默忽略");
    }

    @Test
    void overwritesObjectWithSameKey() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        useTenant(tenantId);
        byte[] second = "second version".getBytes(StandardCharsets.UTF_8);

        String path = store.put(projectId, "a.txt", new ByteArrayInputStream(DATA), DATA.length, "text/plain");
        store.put(projectId, "a.txt", new ByteArrayInputStream(second), second.length, "text/plain");

        try (InputStream in = store.get(projectId, path)) {
            assertEquals("second version", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        store.delete(projectId, path);
    }

    @Test
    void rejectsCrossTenantAccess() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID otherTenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        useTenant(tenantId);
        String path = store.put(projectId, "a.txt", new ByteArrayInputStream(DATA), DATA.length, "text/plain");

        useTenant(otherTenantId);
        String otherPath = store.put(projectId, "a.txt", new ByteArrayInputStream(DATA), DATA.length, "text/plain");
        assertEquals(otherTenantId + "/" + projectId + "/a.txt", otherPath, "写入落在当前租户前缀下");
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> store.get(projectId, path)), "其他租户不可读");
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> store.delete(projectId, path)), "其他租户不可删");
        store.delete(projectId, otherPath);

        useTenant(tenantId);
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> store.get(projectId, otherPath)),
                "另一租户写入的对象对当前租户不可见");
        try (InputStream in = store.get(projectId, path)) {
            assertEquals("hello object store", new String(in.readAllBytes(), StandardCharsets.UTF_8),
                    "原租户对象未被影响");
        }
        store.delete(projectId, path);
    }

    @Test
    void rejectsCrossProjectAccessInSameTenant() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID otherProjectId = UUID.randomUUID();
        useTenant(tenantId);
        String path = store.put(projectId, "a.txt", new ByteArrayInputStream(DATA), DATA.length, "text/plain");

        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> store.get(otherProjectId, path)), "同租户其他项目不可读");
        assertEquals(ErrorCode.FORBIDDEN, codeOf(() -> store.delete(otherProjectId, path)), "同租户其他项目不可删");

        store.delete(projectId, path);
    }

    @Test
    void rejectsIllegalPathsAndMissingTenant() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();

        assertEquals(ErrorCode.UNAUTHORIZED, codeOf(() -> store.get(projectId, tenantId + "/" + projectId + "/a.txt")));

        useTenant(tenantId);

        assertEquals(ErrorCode.BAD_REQUEST, codeOf(() -> store.put(projectId, "reports/../../etc/passwd",
                new ByteArrayInputStream(DATA), DATA.length, "text/plain")));
        assertEquals(ErrorCode.BAD_REQUEST, codeOf(() -> store.get(projectId, "  ")));
    }
}
