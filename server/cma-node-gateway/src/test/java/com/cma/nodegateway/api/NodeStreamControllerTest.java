package com.cma.nodegateway.api;

import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.lang.reflect.Method;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点状态推送接口：权限码、租户与项目透传 */
class NodeStreamControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    @Test
    void subscribesWithTenantAndProject() {
        NodeStatusStream stream = mock(NodeStatusStream.class);
        SseEmitter emitter = new SseEmitter();
        when(stream.subscribe(TENANT, PROJECT)).thenReturn(emitter);
        NodeStreamController controller = new NodeStreamController(stream);

        SseEmitter result = controller.nodes(principal(), PROJECT);

        assertSame(emitter, result);
        verify(stream).subscribe(TENANT, PROJECT);
    }

    @Test
    void requiresWorkbenchPermission() throws Exception {
        Method method = NodeStreamController.class.getDeclaredMethod("nodes", TenantAware.class, UUID.class);
        RequirePerm annotation = method.getAnnotation(RequirePerm.class);
        assertNotNull(annotation, "推送接口必须标注 @RequirePerm");
        assertEquals(Permission.WORKBENCH, annotation.value());
    }

    private static TenantAware principal() {
        return new TenantAware() {
            @Override
            public UUID tenantId() {
                return TENANT;
            }

            @Override
            public UUID userId() {
                return USER;
            }
        };
    }
}
