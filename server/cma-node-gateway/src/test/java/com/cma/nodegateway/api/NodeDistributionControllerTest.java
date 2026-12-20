package com.cma.nodegateway.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 节点安装包分发：安装脚本、二进制下载与 SHA-256 校验和 */
class NodeDistributionControllerTest {

    private static final String SCRIPT = "#!/usr/bin/env bash\necho install\n";

    @TempDir
    Path distDir;

    private NodeDistributionController controller;

    @BeforeEach
    void setUp() throws IOException {
        Files.writeString(distDir.resolve("cma-node-linux-amd64"), "amd64-binary");
        Files.writeString(distDir.resolve("cma-node-linux-arm64"), "arm64-binary");
        controller = new NodeDistributionController(distDir.toString(),
                new ByteArrayResource(SCRIPT.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void installScriptServedWithoutAuthentication() {
        ResponseEntity<String> response = controller.installScript();

        assertEquals(200, response.getStatusCode().value());
        assertEquals(SCRIPT, response.getBody());
        assertNotNull(response.getHeaders().getContentType());
        assertEquals("text/x-shellscript;charset=UTF-8", response.getHeaders().getContentType().toString());
    }

    @Test
    void downloadReturnsBinaryWithChecksumHeaders() throws Exception {
        ResponseEntity<Resource> response = controller.download("cma-node-linux-amd64");

        assertEquals(200, response.getStatusCode().value());
        assertEquals("application/octet-stream", response.getHeaders().getContentType().toString());
        assertEquals(12, response.getHeaders().getContentLength());
        assertTrue(response.getHeaders().getContentDisposition().getFilename().endsWith("cma-node-linux-amd64"));
        byte[] body;
        try (var in = response.getBody().getInputStream()) {
            body = in.readAllBytes();
        }
        assertArrayEquals("amd64-binary".getBytes(StandardCharsets.UTF_8), body);
    }

    @Test
    void checksumEndpointReturnsSha256OfArtifact() throws Exception {
        ResponseEntity<Resource> response = controller.download("cma-node-linux-arm64.sha256");

        assertEquals(200, response.getStatusCode().value());
        String body;
        try (var in = response.getBody().getInputStream()) {
            body = new String(in.readAllBytes(), StandardCharsets.US_ASCII);
        }
        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("arm64-binary".getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected + "  cma-node\n", body);
    }

    @Test
    void unknownArtifactIsNotFound() {
        BizException error = assertThrows(BizException.class, () -> controller.download("cma-node-linux-riscv64"));
        assertEquals(ErrorCode.NOT_FOUND, error.errorCode());
    }

    @Test
    void missingArtifactReportsDistributionUnavailable() throws IOException {
        Files.delete(distDir.resolve("cma-node-linux-arm64"));

        BizException error = assertThrows(BizException.class, () -> controller.download("cma-node-linux-arm64"));
        assertEquals(ErrorCode.NODE_DIST_UNAVAILABLE, error.errorCode());

        BizException scriptError = assertThrows(BizException.class, controller::installScript);
        assertEquals(ErrorCode.NODE_DIST_UNAVAILABLE, scriptError.errorCode());
    }
}
