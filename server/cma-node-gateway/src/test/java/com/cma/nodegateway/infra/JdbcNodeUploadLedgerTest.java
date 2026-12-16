package com.cma.nodegateway.infra;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 上报序号账本：同一 (node_id, seq) 只入账一次，重复上报返回 false */
@ExtendWith(MockitoExtension.class)
class JdbcNodeUploadLedgerTest {

    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private JdbcNodeUploadLedger ledger;

    @BeforeEach
    void setUp() {
        ledger = new JdbcNodeUploadLedger(jdbc);
    }

    @Test
    void recordReturnsTrueWhenRowInserted() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of(42L));

        assertTrue(ledger.record(NODE, TENANT, 42L, "host_record"));
    }

    @Test
    void recordReturnsFalseWhenSequenceAlreadyBooked() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        assertFalse(ledger.record(NODE, TENANT, 42L, "host_record"), "重复序号不再入账");
    }

    @Test
    void recordPassesNodeTenantSequenceAndKind() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of(1L));

        ledger.record(NODE, TENANT, 7L, "task_event");

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(anyString(), any(RowMapper.class), args.capture());
        assertEquals(NODE, args.getValue()[0]);
        assertEquals(TENANT, args.getValue()[1]);
        assertEquals(7L, args.getValue()[2]);
        assertEquals("task_event", args.getValue()[3]);
    }

    @Test
    void purgeOlderThanDeletesRowsBeforeThreshold() {
        when(jdbc.update(anyString(), eq(Timestamp.from(AT)))).thenReturn(12);

        assertEquals(12, ledger.purgeOlderThan(AT));
    }
}
