package com.cma.nodegateway.infra;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 内置 CA 配置：是否显式配置、路径解析与 toString 不泄露私钥路径 */
class NodeCertificateAuthorityPropertiesTest {

    @Test
    void configuredOnlyWhenBothCertificateAndKeyPresent() {
        assertTrue(new NodeCertificateAuthorityProperties("/ca/ca.crt", "/ca/ca.key", "./data/ca", true).configured());
        assertFalse(new NodeCertificateAuthorityProperties("", "/ca/ca.key", "./data/ca", true).configured());
        assertFalse(new NodeCertificateAuthorityProperties("/ca/ca.crt", "   ", "./data/ca", true).configured());
        assertFalse(new NodeCertificateAuthorityProperties(null, null, "./data/ca", true).configured());
    }

    @Test
    void exposesPaths() {
        NodeCertificateAuthorityProperties properties =
                new NodeCertificateAuthorityProperties("/ca/ca.crt", "/ca/ca.key", "/var/lib/cma/ca", false);

        assertEquals(Path.of("/ca/ca.crt"), properties.certificatePath());
        assertEquals(Path.of("/ca/ca.key"), properties.privateKeyPath());
        assertEquals(Path.of("/var/lib/cma/ca"), properties.directoryPath());
        assertFalse(properties.autoGenerate());
    }

    @Test
    void toStringDoesNotLeakPrivateKeyPath() {
        String text = new NodeCertificateAuthorityProperties("/ca/ca.crt", "/secret/ca.key", "./data/ca", true)
                .toString();

        assertFalse(text.contains("/secret/ca.key"), "日志不得输出私钥路径");
        assertTrue(text.contains("/ca/ca.crt"));
        assertTrue(text.contains("autoGenerate=true"));
    }
}
