package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CredentialService;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CredentialControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private CredentialService service;

    private CredentialController controller;
    private final TenantAware principal = new TenantAware() {
        @Override
        public UUID tenantId() {
            return TENANT;
        }

        @Override
        public UUID userId() {
            return USER;
        }
    };

    @BeforeEach
    void setUp() {
        controller = new CredentialController(service);
    }

    @Test
    void listsMetadataWithoutSecrets() {
        when(service.list(TENANT, PROJECT)).thenReturn(List.of(
                new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_KEY, NODE, true, NOW, NOW)));
        ApiResponse<List<CredentialDtos.CredentialResponse>> response = controller.list(principal, PROJECT);
        assertEquals(1, response.data().size());
        CredentialDtos.CredentialResponse item = response.data().get(0);
        assertEquals("prod-ssh", item.alias());
        assertEquals("ssh_key", item.type());
        assertEquals(NODE, item.nodeId());
        assertFalse(item.toString().contains("secret"));
    }

    @Test
    void savesCredentialAndReturnsMetadata() {
        when(service.save(TENANT, PROJECT, USER, "prod-ssh", NODE, "ssh_password", "readonly", "secret-value", null,
                true)).thenReturn(new CredentialMetadata(TENANT, PROJECT, "prod-ssh", CredentialType.SSH_PASSWORD, NODE,
                true, NOW, NOW));
        CredentialDtos.SaveRequest request = new CredentialDtos.SaveRequest("prod-ssh", NODE, "ssh_password",
                "readonly", "secret-value", null, true);

        ApiResponse<CredentialDtos.CredentialResponse> response = controller.save(principal, PROJECT, request);

        assertEquals("prod-ssh", response.data().alias());
        assertEquals("ssh_password", response.data().type());
        assertFalse(response.data().toString().contains("secret-value"));
    }

    @Test
    void deletesCredential() {
        controller.delete(principal, PROJECT, "prod-ssh");
        verify(service).delete(TENANT, PROJECT, USER, "prod-ssh");
    }
}
