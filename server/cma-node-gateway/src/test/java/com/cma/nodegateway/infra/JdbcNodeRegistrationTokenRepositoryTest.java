package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeRegistrationToken;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 注册令牌仓储：只保存令牌摘要、标记使用为幂等更新 */
@ExtendWith(MockitoExtension.class)
class JdbcNodeRegistrationTokenRepositoryTest {

    private static final UUID TOKEN = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CREATOR = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-16T00:00:00Z");
    private static final String HASH = "a".repeat(64);

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private ResultSet rs;

    private JdbcNodeRegistrationTokenRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcNodeRegistrationTokenRepository(jdbc);
    }

    private static NodeRegistrationToken token(Instant usedAt) {
        return new NodeRegistrationToken(TOKEN, TENANT, PROJECT, "collect", AT.plusSeconds(86400), usedAt, CREATOR, AT);
    }

    @Test
    void insertStoresDigestNotPlainToken() {
        repository.insert(token(null), HASH);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        assertEquals(9, args.getValue().length);
        assertEquals(TOKEN, args.getValue()[0]);
        assertEquals(TENANT, args.getValue()[1]);
        assertEquals(PROJECT, args.getValue()[2]);
        assertEquals("collect", args.getValue()[3]);
        assertEquals(Timestamp.from(AT.plusSeconds(86400)), args.getValue()[4]);
        assertNull(args.getValue()[5], "未使用时 used_at 为空");
        assertEquals(CREATOR, args.getValue()[6]);
        assertEquals(Timestamp.from(AT), args.getValue()[7]);
        assertEquals(HASH, args.getValue()[8], "只保存令牌摘要");
    }

    @Test
    void insertWritesUsedAtWhenAlreadyConsumed() {
        repository.insert(token(AT.plusSeconds(60)), HASH);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        assertEquals(Timestamp.from(AT.plusSeconds(60)), args.getValue()[5]);
    }

    @Test
    void findByTokenHashMapsRow() throws Exception {
        when(rs.getObject("id", UUID.class)).thenReturn(TOKEN);
        when(rs.getObject("tenant_id", UUID.class)).thenReturn(TENANT);
        when(rs.getObject("project_id", UUID.class)).thenReturn(PROJECT);
        when(rs.getString("mode")).thenReturn("migrate");
        when(rs.getTimestamp("expires_at")).thenReturn(Timestamp.from(AT.plusSeconds(86400)));
        when(rs.getTimestamp("used_at")).thenReturn(null);
        when(rs.getObject("created_by", UUID.class)).thenReturn(CREATOR);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(AT));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });

        Optional<NodeRegistrationToken> found = repository.findByTokenHash(HASH);

        assertTrue(found.isPresent());
        NodeRegistrationToken token = found.orElseThrow();
        assertEquals(TOKEN, token.id());
        assertEquals(TENANT, token.tenantId());
        assertEquals(PROJECT, token.projectId());
        assertEquals("migrate", token.mode());
        assertEquals(AT.plusSeconds(86400), token.expiresAt());
        assertNull(token.usedAt());
        assertEquals(CREATOR, token.createdBy());
        assertEquals(AT, token.createdAt());
    }

    @Test
    void findByTokenHashReturnsEmptyWhenAbsent() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        assertTrue(repository.findByTokenHash(HASH).isEmpty());
    }

    @Test
    void markUsedReportsWhetherRowWasUpdated() {
        when(jdbc.update(anyString(), eq(Timestamp.from(AT)), eq(HASH))).thenReturn(1);

        assertTrue(repository.markUsed(HASH, AT));
    }

    @Test
    void markUsedReturnsFalseWhenAlreadyConsumed() {
        when(jdbc.update(anyString(), eq(Timestamp.from(AT)), eq(HASH))).thenReturn(0);

        assertFalse(repository.markUsed(HASH, AT), "并发下已被其他请求消费");
    }
}
