package com.cma.discovery.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcCredentialRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private ResultSet rs;

    private JdbcCredentialRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcCredentialRepository(jdbc);
    }

    private void stubRow() throws Exception {
        when(rs.getObject("tenant_id", UUID.class)).thenReturn(TENANT);
        when(rs.getObject("project_id", UUID.class)).thenReturn(PROJECT);
        when(rs.getString("alias")).thenReturn("prod-ssh");
        when(rs.getString("credential_type")).thenReturn("ssh_key");
        when(rs.getObject("node_id", UUID.class)).thenReturn(NODE);
        when(rs.getBoolean("auto_delete")).thenReturn(true);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(AT));
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(AT));
    }

    @Test
    void mapsRowsAndFiltersByTenantAndProject() throws Exception {
        stubRow();
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });

        List<CredentialMetadata> items = repository.findByProject(TENANT, PROJECT);
        assertEquals(1, items.size());
        CredentialMetadata item = items.get(0);
        assertEquals("prod-ssh", item.alias());
        assertEquals(CredentialType.SSH_KEY, item.type());
        assertEquals(NODE, item.nodeId());
        assertTrue(item.autoDelete());
        assertEquals(AT, item.createdAt());

        Optional<CredentialMetadata> found = repository.find(TENANT, PROJECT, "prod-ssh");
        assertTrue(found.isPresent());
    }

    @Test
    void upsertPassesAllFieldsAndConflictUpdate() {
        CredentialMetadata metadata = new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.WINRM_PASSWORD,
                NODE, false, AT, AT.plusSeconds(5));
        repository.upsert(metadata);
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("on conflict (project_id, alias)"),
                eq(TENANT), eq(PROJECT), eq("prod-ssh"), eq("winrm_password"), eq(NODE), eq(false),
                eq(Timestamp.from(AT)), eq(Timestamp.from(AT.plusSeconds(5))), eq(""), eq(false), eq("ready"));
    }

    @Test
    void deleteClaimRejectsActiveUseAndStaleVersions() {
        var credential = new CredentialMetadata(TENANT, PROJECT, "a", CredentialType.SSH_KEY, NODE,
                true, AT, AT, "v1", true, "ready");
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(TENANT), eq(PROJECT), eq("a"), eq("a")))
                .thenReturn(true, false, false);
        when(jdbc.update(anyString(), eq(TENANT), eq(PROJECT), eq("a"), eq("v1"))).thenReturn(0, 1);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> repository.beginDelete(credential)).errorCode());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> repository.beginDelete(credential)).errorCode());
        repository.beginDelete(credential);
        repository.failDelete(credential);
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("set cleanup_status = 'failed'"),
                eq(TENANT), eq(PROJECT), eq("a"), eq("v1"));
    }

    @Test
    void deleteReturnsWhetherRowWasRemoved() {
        var credential = new CredentialMetadata(TENANT, PROJECT, "a", CredentialType.SSH_KEY, NODE,
                true, AT, AT, "v1", true, "deleting");
        when(jdbc.update(anyString(), eq(TENANT), eq(PROJECT), eq("a"), eq("v1"))).thenReturn(1, 0);
        assertTrue(repository.delete(credential));
        assertFalse(repository.delete(credential));
    }
}
