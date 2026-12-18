package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CredentialDomainTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Test
    void parsesSupportedCredentialTypes() {
        assertEquals(CredentialType.SSH_PASSWORD, CredentialType.parse("ssh_password"));
        assertEquals(CredentialType.SSH_KEY, CredentialType.parse("ssh_key"));
        assertEquals(CredentialType.WINRM_PASSWORD, CredentialType.parse("winrm_password"));
        assertEquals("ssh_key", CredentialType.SSH_KEY.value());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> CredentialType.parse("unknown")).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> CredentialType.parse(null)).errorCode());
    }

    @Test
    void validatesMetadataAliasAndRequiredFields() {
        CredentialMetadata metadata = new CredentialMetadata(TENANT, PROJECT, "prod-ssh_1.key", CredentialType.SSH_KEY,
                NODE, true, NOW, NOW);
        assertEquals("prod-ssh_1.key", metadata.alias());
        for (String alias : new String[]{null, "", "-bad", "has space", "a".repeat(65)}) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                    () -> new CredentialMetadata(TENANT, PROJECT, alias, CredentialType.SSH_KEY, NODE, false, NOW, NOW))
                    .errorCode(), "alias=" + alias);
        }
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialMetadata(TENANT, PROJECT, "a", null, NODE, false, NOW, NOW)).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialMetadata(TENANT, PROJECT, "a", CredentialType.SSH_KEY, null, false, NOW, NOW))
                .errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialMetadata(TENANT, PROJECT, "a", CredentialType.SSH_KEY, NODE, false, null, NOW))
                .errorCode());
    }

    @Test
    void payloadDefensivelyCopiesSecretAndDefaultsPassphrase() {
        byte[] secret = "secret-value".getBytes(StandardCharsets.UTF_8);
        CredentialPayload payload = new CredentialPayload("a", CredentialType.SSH_PASSWORD, "u", secret, null, true);
        secret[0] = 'X';
        assertEquals("secret-value", new String(payload.secret(), StandardCharsets.UTF_8));
        assertEquals("", payload.passphrase());
        assertNotEquals(secret, payload.secret());

        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialPayload("", CredentialType.SSH_PASSWORD, "u", "s".getBytes(), "", false))
                .errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialPayload("a", null, "u", "s".getBytes(), "", false)).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialPayload("a", CredentialType.SSH_PASSWORD, "", "s".getBytes(), "", false)).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> new CredentialPayload("a", CredentialType.SSH_PASSWORD, "u", new byte[0], "", false)).errorCode());
    }
}
