package com.cma.perf.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcMetricProjectAccessTest {

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void allowsActiveProjectAndRejectsArchivedOrMissing() {
        UUID tenant = UUID.randomUUID();
        UUID active = UUID.randomUUID();
        UUID archived = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        when(jdbc.queryForList(contains("select status from project where tenant_id = ? and id = ?"),
                eq(String.class), eq(tenant), eq(active))).thenReturn(List.of("active"));
        when(jdbc.queryForList(contains("select status from project where tenant_id = ? and id = ?"),
                eq(String.class), eq(tenant), eq(archived))).thenReturn(List.of("archived"));
        when(jdbc.queryForList(contains("select status from project where tenant_id = ? and id = ?"),
                eq(String.class), eq(tenant), eq(missing))).thenReturn(List.of());

        JdbcMetricProjectAccess access = new JdbcMetricProjectAccess(jdbc);
        assertDoesNotThrow(() -> access.requireWritable(tenant, active));

        BizException archivedError = assertThrows(BizException.class, () -> access.requireWritable(tenant, archived));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, archivedError.errorCode());

        BizException missingError = assertThrows(BizException.class, () -> access.requireWritable(tenant, missing));
        assertEquals(ErrorCode.NOT_FOUND, missingError.errorCode());
    }
}
