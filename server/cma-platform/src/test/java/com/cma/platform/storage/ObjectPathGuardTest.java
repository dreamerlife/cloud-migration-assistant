package com.cma.platform.storage;

import com.cma.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 对象路径前缀校验：{tenant}/{project}/ 之外一律拒绝 */
class ObjectPathGuardTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID OTHER_TENANT_ID = UUID.randomUUID();
    private static final UUID OTHER_PROJECT_ID = UUID.randomUUID();

    @Test
    void prefixEndsWithSeparator() {
        assertEquals(TENANT_ID + "/" + PROJECT_ID + "/", ObjectPathGuard.prefix(TENANT_ID, PROJECT_ID));
    }

    @Test
    void acceptsPathInsidePrefix() {
        String key = TENANT_ID + "/" + PROJECT_ID + "/reports/a.docx";

        assertEquals(key, ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
    }

    @Test
    void normalizesLeadingSeparator() {
        String key = "/" + TENANT_ID + "/" + PROJECT_ID + "/a.txt";

        assertEquals(TENANT_ID + "/" + PROJECT_ID + "/a.txt",
                ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
    }

    @Test
    void rejectsOtherTenant() {
        String key = OTHER_TENANT_ID + "/" + PROJECT_ID + "/a.txt";

        BizException e = assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
        assertEquals(40301, e.code());
    }

    @Test
    void rejectsOtherProject() {
        String key = TENANT_ID + "/" + OTHER_PROJECT_ID + "/a.txt";

        BizException e = assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
        assertEquals(40301, e.code());
    }

    @Test
    void rejectsPrefixLookalike() {
        String key = TENANT_ID + "/" + PROJECT_ID + "-evil/a.txt";

        assertThrows(BizException.class, () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
    }

    @Test
    void rejectsParentDirectorySegments() {
        String key = TENANT_ID + "/" + PROJECT_ID + "/../../" + OTHER_TENANT_ID + "/x/a.txt";

        BizException e = assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, key));
        assertEquals(40001, e.code());
        assertTrue(e.getMessage().contains("上级目录"));
    }

    @Test
    void rejectsEmptyPathAndMissingIds() {
        assertEquals(40001, assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, "  ")).code());
        assertEquals(40001, assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, PROJECT_ID, null)).code());
        assertEquals(40001, assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(null, PROJECT_ID, "a.txt")).code());
        assertEquals(40001, assertThrows(BizException.class,
                () -> ObjectPathGuard.requireWithin(TENANT_ID, null, "a.txt")).code());
    }
}
