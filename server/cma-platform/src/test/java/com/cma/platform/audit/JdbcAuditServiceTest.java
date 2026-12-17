package com.cma.platform.audit;

import com.cma.common.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 审计写入：上下文取租户与操作人、显式上下文、失败不影响业务 */
@ExtendWith(MockitoExtension.class)
class JdbcAuditServiceTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private JdbcAuditService service() {
        return new JdbcAuditService(jdbc, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void writesFromContext() {
        TenantContext.set(TENANT_ID.toString(), USER_ID.toString());

        service().record(PROJECT_ID, AuditActions.PROJECT_CREATE, "项目", Map.of("customer", "客户"));

        verify(jdbc).update(anyString(), any(), eq(TENANT_ID), eq(PROJECT_ID), eq(USER_ID.toString()),
                eq(AuditActions.PROJECT_CREATE), eq("项目"), eq("{\"customer\":\"客户\"}"),
                eq(Timestamp.from(NOW)));
    }

    @Test
    void writesWithExplicitContext() {
        service().record(TENANT_ID, USER_ID, null, AuditActions.LOGIN_SUCCESS, "user@example.com",
                Map.of("result", "ok"));

        verify(jdbc).update(anyString(), any(), eq(TENANT_ID), isNull(), eq(USER_ID.toString()),
                eq(AuditActions.LOGIN_SUCCESS), eq("user@example.com"), eq("{\"result\":\"ok\"}"),
                eq(Timestamp.from(NOW)));
    }

    @Test
    void skipsWithoutContext() {
        service().record(AuditActions.LOGIN_SUCCESS, "user@example.com", Map.of());

        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void skipsWithoutExplicitTenantOrActor() {
        service().record(null, USER_ID, null, AuditActions.LOGIN_SUCCESS, "user@example.com", Map.of());

        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void writesAtExplicitTime() {
        Instant at = NOW.minusSeconds(30);
        service().recordAt(TENANT_ID, USER_ID, PROJECT_ID, AuditActions.COLLECT_COMMAND, "10.0.0.5",
                Map.of("command", "hostname"), at);

        verify(jdbc).update(anyString(), any(), eq(TENANT_ID), eq(PROJECT_ID), eq(USER_ID.toString()),
                eq(AuditActions.COLLECT_COMMAND), eq("10.0.0.5"), eq("{\"command\":\"hostname\"}"),
                eq(Timestamp.from(at)));
    }

    @Test
    void writesNullDetailWhenEmpty() {
        service().record(TENANT_ID, USER_ID, PROJECT_ID, AuditActions.PROJECT_UPDATE, "项目", Map.of());

        verify(jdbc).update(anyString(), any(), eq(TENANT_ID), eq(PROJECT_ID), eq(USER_ID.toString()),
                eq(AuditActions.PROJECT_UPDATE), eq("项目"), isNull(), eq(Timestamp.from(NOW)));
    }

    @Test
    void writesNullDetailWhenUnserializable() {
        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        Map<String, Object> broken = Map.of("items", cyclic);

        service().record(TENANT_ID, USER_ID, PROJECT_ID, AuditActions.PROJECT_UPDATE, "项目", broken);

        verify(jdbc).update(anyString(), any(), eq(TENANT_ID), eq(PROJECT_ID), eq(USER_ID.toString()),
                eq(AuditActions.PROJECT_UPDATE), eq("项目"), isNull(), eq(Timestamp.from(NOW)));
    }

    @Test
    void swallowsWriteFailure() {
        doThrow(new IllegalStateException("db down"))
                .when(jdbc).update(anyString(), any(), any(), any(), any(), any(), any(), any(), any());

        assertDoesNotThrow(() -> service().record(TENANT_ID, USER_ID, PROJECT_ID, AuditActions.EXPORT,
                "audit-logs", Map.of()));
    }
}
