package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialPayload;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeCredentialChannel;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-01 凭据用例：先下发节点确认再存元数据、审计不含明文、失败不落库、自动删除 */
@ExtendWith(MockitoExtension.class)
class CredentialServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID OTHER_NODE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final String SECRET = "S3CR3T-MARKER-plaintext";

    @Mock
    private CredentialRepository repository;
    @Mock
    private NodeCredentialChannel channel;
    @Mock
    private AuditService auditService;

    private CredentialService service;

    @BeforeEach
    void setUp() {
        service = new CredentialService(repository, channel, auditService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void saveStoresOnNodeFirstThenMetadataAndAuditsWithoutSecret() {
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.empty());

        CredentialMetadata saved = service.save(TENANT, PROJECT, ACTOR, "prod-ssh", NODE, "ssh_password",
                "readonly", SECRET, null, true);

        ArgumentCaptor<CredentialPayload> payload = ArgumentCaptor.forClass(CredentialPayload.class);
        verify(channel).store(eq(TENANT), eq(PROJECT), eq(NODE), payload.capture());
        assertEquals("prod-ssh", payload.getValue().alias());
        assertEquals(CredentialType.SSH_PASSWORD, payload.getValue().type());
        assertEquals("readonly", payload.getValue().username());
        assertEquals(SECRET, new String(payload.getValue().secret(), StandardCharsets.UTF_8));
        assertEquals("", payload.getValue().passphrase());
        assertTrue(payload.getValue().autoDelete());

        verify(repository).upsert(saved);
        assertEquals(payload.getValue().version(), saved.version());
        assertFalse(saved.version().isBlank());
        assertEquals(NOW, saved.createdAt());
        assertEquals(NOW, saved.updatedAt());
        assertTrue(saved.autoDelete());

        ArgumentCaptor<Map<String, Object>> detail = detailCaptor();
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.CREDENTIAL_USE),
                eq("prod-ssh"), detail.capture());
        assertFalse(String.valueOf(detail.getValue()).contains(SECRET), "审计详情不得包含凭据明文");
        assertEquals("store", detail.getValue().get("action"));
        assertEquals("ssh_password", detail.getValue().get("type"));
    }

    @Test
    void saveUpdateKeepsCreatedAtAndRejectsNodeChange() {
        Instant earlier = NOW.minusSeconds(60);
        CredentialMetadata existing = new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_KEY, NODE,
                false, earlier, earlier);
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.of(existing));

        CredentialMetadata updated = service.save(TENANT, PROJECT, ACTOR, "prod-ssh", NODE, "ssh_key",
                "readonly", SECRET, "pass", false);
        assertEquals(earlier, updated.createdAt());
        assertEquals(NOW, updated.updatedAt());
        verify(channel).store(eq(TENANT), eq(PROJECT), eq(NODE), any());

        CredentialMetadata other = new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_KEY,
                OTHER_NODE, false, earlier, earlier);
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.of(other));
        BizException conflict = assertThrows(BizException.class,
                () -> service.save(TENANT, PROJECT, ACTOR, "prod-ssh", NODE, "ssh_key", "u", SECRET, "", false));
        assertEquals(ErrorCode.CONFLICT, conflict.errorCode());
    }

    @Test
    void saveDoesNotPersistWhenNodeFails() {
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.empty());
        doThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"))
                .when(channel).store(any(), any(), any(), any());

        BizException e = assertThrows(BizException.class,
                () -> service.save(TENANT, PROJECT, ACTOR, "prod-ssh", NODE, "ssh_password", "u", SECRET, "", false));
        assertEquals(ErrorCode.NODE_OFFLINE, e.errorCode());
        verify(repository, never()).upsert(any());
        verify(auditService, never()).record(any(), any(), any(), anyString(), anyString(), anyMap());
    }

    @Test
    void saveRejectsUnsupportedTypeBeforeNodeCall() {
        BizException e = assertThrows(BizException.class,
                () -> service.save(TENANT, PROJECT, ACTOR, "prod-ssh", NODE, "token", "u", SECRET, "", false));
        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
        verify(channel, never()).store(any(), any(), any(), any());
    }

    @Test
    void listDelegatesToRepository() {
        List<CredentialMetadata> items = List.of(new CredentialMetadata(TENANT, PROJECT, "a", CredentialType.SSH_KEY,
                NODE, false, NOW, NOW));
        when(repository.findByProject(TENANT, PROJECT)).thenReturn(items);
        assertEquals(items, service.list(TENANT, PROJECT));
    }

    @Test
    void deleteRemovesFromNodeThenMetadataAndAudits() {
        CredentialMetadata existing = new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_KEY, NODE,
                true, NOW, NOW);
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.of(existing));

        when(repository.delete(existing)).thenReturn(true);
        service.delete(TENANT, PROJECT, ACTOR, "prod-ssh");

        verify(channel).delete(TENANT, PROJECT, NODE, "prod-ssh", "");
        verify(repository).beginDelete(existing);
        verify(repository).delete(existing);
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.CREDENTIAL_USE),
                eq("prod-ssh"), anyMap());
    }

    @Test
    void deleteMissingReturnsNotFoundAndKeepsMetadataOnNodeFailure() {
        when(repository.find(TENANT, PROJECT, "missing")).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, "missing")).errorCode());

        CredentialMetadata existing = new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_KEY, NODE,
                false, NOW, NOW);
        when(repository.find(TENANT, PROJECT, "prod-ssh")).thenReturn(Optional.of(existing));
        doThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"))
                .when(channel).delete(TENANT, PROJECT, NODE, "prod-ssh", "");
        assertEquals(ErrorCode.NODE_OFFLINE, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, "prod-ssh")).errorCode());
        verify(repository, never()).delete(any());
        verify(repository).failDelete(existing);
    }

    @Test
    void releaseAfterTaskOnlyDeletesAutoDeleteCredentials() {
        CredentialMetadata keep = new CredentialMetadata(TENANT, PROJECT, "keep", CredentialType.SSH_KEY, NODE,
                false, NOW, NOW);
        when(repository.find(TENANT, PROJECT, "keep")).thenReturn(Optional.of(keep));
        assertFalse(service.releaseAfterTask(TENANT, PROJECT, ACTOR, "keep", ""));
        verify(channel, never()).delete(any(), any(), any(), anyString(), anyString());

        when(repository.find(TENANT, PROJECT, "missing")).thenReturn(Optional.empty());
        assertFalse(service.releaseAfterTask(TENANT, PROJECT, ACTOR, "missing", ""));

        CredentialMetadata auto = new CredentialMetadata(TENANT, PROJECT, "auto", CredentialType.SSH_KEY, NODE,
                true, NOW, NOW);
        when(repository.find(TENANT, PROJECT, "auto")).thenReturn(Optional.of(auto));
        assertFalse(service.releaseAfterTask(TENANT, PROJECT, ACTOR, "auto", "different"));
        verify(repository, never()).beginDelete(any());
        when(repository.delete(auto)).thenReturn(true);
        assertTrue(service.releaseAfterTask(TENANT, PROJECT, ACTOR, "auto", ""));
        verify(channel).delete(TENANT, PROJECT, NODE, "auto", "");
        verify(repository).delete(auto);
        ArgumentCaptor<Map<String, Object>> detail = detailCaptor();
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.CREDENTIAL_USE),
                eq("auto"), detail.capture());
        assertEquals("auto_delete", detail.getValue().get("action"));
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> detailCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }
}
