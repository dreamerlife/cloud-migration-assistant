package com.cma.nodegateway.infra;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点目录：注册写入、按节点解析租户、列出有节点的租户（任务 #14） */
@ExtendWith(MockitoExtension.class)
class JdbcNodeDirectoryTest {

    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();

    @Mock
    private JdbcTemplate jdbc;

    private JdbcNodeDirectory directory;

    @BeforeEach
    void setUp() {
        directory = new JdbcNodeDirectory(jdbc);
    }

    @Test
    void registerIsIdempotentOnNodeId() {
        directory.register(NODE, TENANT);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        assertEquals(NODE, args.getValue()[0]);
        assertEquals(TENANT, args.getValue()[1]);
    }

    @Test
    void findTenantIdReturnsTenantWhenPresent() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(TENANT));

        assertEquals(Optional.of(TENANT), directory.findTenantId(NODE));
    }

    @Test
    void findTenantIdReturnsEmptyWhenMissing() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        assertTrue(directory.findTenantId(NODE).isEmpty());
    }

    @Test
    void listsDistinctTenantIds() {
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of(TENANT));

        assertEquals(List.of(TENANT), directory.listTenantIds());
        assertFalse(directory.listTenantIds().isEmpty());
    }
}
