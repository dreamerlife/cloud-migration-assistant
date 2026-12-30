package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点仓储：写入参数、行映射与各更新语句的租户条件 */
@ExtendWith(MockitoExtension.class)
class JdbcNodeRepositoryTest {

    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private ResultSet rs;

    private JdbcNodeRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcNodeRepository(jdbc);
    }

    private static NodeRecord node() {
        return new NodeRecord(NODE, TENANT, PROJECT, "collect", "采集节点-1", "1.0.0", "serial-1",
                AT.plusSeconds(86400), AT, null, 0, null);
    }

    /** 让 jdbc.query(sql, rowMapper, args…) 用给定的 ResultSet 走一遍真实行映射 */
    private void stubQueryWithRow() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });
    }

    private void stubRow() throws Exception {
        when(rs.getObject("id", UUID.class)).thenReturn(NODE);
        when(rs.getObject("tenant_id", UUID.class)).thenReturn(TENANT);
        when(rs.getObject("project_id", UUID.class)).thenReturn(PROJECT);
        when(rs.getString("mode")).thenReturn("collect");
        when(rs.getString("name")).thenReturn("采集节点-1");
        when(rs.getString("version")).thenReturn("1.0.0");
        when(rs.getString("cert_serial")).thenReturn("serial-1");
        when(rs.getTimestamp("cert_expires_at")).thenReturn(Timestamp.from(AT.plusSeconds(86400)));
        when(rs.getTimestamp("registered_at")).thenReturn(Timestamp.from(AT));
        when(rs.getTimestamp("last_seen")).thenReturn(Timestamp.from(AT.plusSeconds(30)));
        when(rs.getLong("last_seq")).thenReturn(7L);
        when(rs.getTimestamp("revoked_at")).thenReturn(null);
        when(rs.getString("agent_advertise_addr")).thenReturn("10.0.0.9:8443");
    }

    @Test
    void insertWritesAllColumns() {
        repository.insert(node());

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        assertEquals(13, args.getValue().length);
        assertEquals(NODE, args.getValue()[0]);
        assertEquals(TENANT, args.getValue()[1]);
        assertEquals(PROJECT, args.getValue()[2]);
        assertEquals("collect", args.getValue()[3]);
        assertEquals("采集节点-1", args.getValue()[4]);
        assertEquals("1.0.0", args.getValue()[5]);
        assertEquals("serial-1", args.getValue()[6]);
        assertEquals(Timestamp.from(AT.plusSeconds(86400)), args.getValue()[7]);
        assertEquals(Timestamp.from(AT), args.getValue()[8]);
        assertNull(args.getValue()[9], "首次注册尚无心跳");
        assertEquals(0L, args.getValue()[10]);
        assertNull(args.getValue()[11]);
        assertNull(args.getValue()[12], "注册时尚未上报 Agent 接入地址");
    }

    @Test
    void findByIdMapsRow() throws Exception {
        stubRow();
        stubQueryWithRow();

        Optional<NodeRecord> found = repository.findById(NODE);

        assertTrue(found.isPresent());
        NodeRecord node = found.orElseThrow();
        assertEquals(NODE, node.id());
        assertEquals(TENANT, node.tenantId());
        assertEquals(PROJECT, node.projectId());
        assertEquals("collect", node.mode());
        assertEquals("采集节点-1", node.name());
        assertEquals("1.0.0", node.version());
        assertEquals("serial-1", node.certSerial());
        assertEquals(AT.plusSeconds(86400), node.certExpiresAt());
        assertEquals(AT, node.registeredAt());
        assertEquals(AT.plusSeconds(30), node.lastSeen());
        assertEquals(7L, node.lastSeq());
        assertNull(node.revokedAt());
        assertEquals("10.0.0.9:8443", node.agentAdvertiseAddr());
    }

    @Test
    void findByIdReturnsEmptyWhenAbsent() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        assertTrue(repository.findById(NODE).isEmpty());
    }

    @Test
    void findByProjectFiltersByTenantAndProject() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        assertEquals(List.of(), repository.findByProject(TENANT, PROJECT));

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(anyString(), any(RowMapper.class), args.capture());
        assertEquals(TENANT, args.getValue()[0]);
        assertEquals(PROJECT, args.getValue()[1]);
    }

    @Test
    void touchUpdatesLastSeenAndVersion() {
        repository.touch(NODE, TENANT, AT, "1.1.0");

        verify(jdbc).update(anyString(), eq(Timestamp.from(AT)), eq("1.1.0"), eq(NODE), eq(TENANT));
    }

    @Test
    void advanceSeqOnlyMovesForward() {
        repository.advanceSeq(NODE, TENANT, 42L);

        verify(jdbc).update(anyString(), eq(42L), eq(NODE), eq(TENANT), eq(42L));
    }

    @Test
    void updateCertificateWritesSerialAndExpiry() {
        repository.updateCertificate(NODE, TENANT, "serial-2", AT.plusSeconds(172800));

        verify(jdbc).update(anyString(), eq("serial-2"), eq(Timestamp.from(AT.plusSeconds(172800))), eq(NODE),
                eq(TENANT));
    }

    @Test
    void updateAgentAdvertiseAddrWritesAddressWithinTenant() {
        repository.updateAgentAdvertiseAddr(NODE, TENANT, "10.0.0.9:8443");

        verify(jdbc).update(anyString(), eq("10.0.0.9:8443"), eq(NODE), eq(TENANT));
    }

    @Test
    void revokeMarksRevokedAt() {
        repository.revoke(NODE, TENANT, AT);

        verify(jdbc).update(anyString(), eq(Timestamp.from(AT)), eq(NODE), eq(TENANT));
    }

    @Test
    void nullTimestampsMapToNull() throws Exception {
        when(rs.getObject("id", UUID.class)).thenReturn(NODE);
        when(rs.getObject("tenant_id", UUID.class)).thenReturn(TENANT);
        when(rs.getObject("project_id", UUID.class)).thenReturn(PROJECT);
        when(rs.getString("mode")).thenReturn("migrate");
        when(rs.getString("name")).thenReturn("迁移节点-1");
        when(rs.getString("version")).thenReturn(null);
        when(rs.getString("cert_serial")).thenReturn(null);
        when(rs.getTimestamp("cert_expires_at")).thenReturn(null);
        when(rs.getTimestamp("registered_at")).thenReturn(null);
        when(rs.getTimestamp("last_seen")).thenReturn(null);
        when(rs.getLong("last_seq")).thenReturn(0L);
        when(rs.getTimestamp("revoked_at")).thenReturn(null);
        stubQueryWithRow();

        NodeRecord node = repository.findById(NODE).orElseThrow();

        assertNull(node.version());
        assertNull(node.certSerial());
        assertNull(node.certExpiresAt());
        assertNull(node.registeredAt());
        assertNull(node.lastSeen());
        assertNull(node.revokedAt());
    }
}
