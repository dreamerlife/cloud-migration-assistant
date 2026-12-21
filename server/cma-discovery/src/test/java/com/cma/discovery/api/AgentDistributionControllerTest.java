package com.cma.discovery.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentDistributionControllerTest {

    private static final String SCRIPT = "#!/usr/bin/env bash\necho agent-install\n";

    private AgentDistributionController controller(Path dir) throws Exception {
        Resource script = new ByteArrayResource(SCRIPT.getBytes(StandardCharsets.UTF_8));
        return new AgentDistributionController(dir.toString(), script);
    }

    @Test
    void servesInstallScriptAndArtifacts(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("cma-agent-linux-amd64"), "agent-amd64");
        Files.writeString(dir.resolve("cma-agent-linux-arm64"), "agent-arm64");
        AgentDistributionController c = controller(dir);

        var script = c.installScript();
        assertEquals(SCRIPT, script.getBody());
        assertTrue(script.getHeaders().getContentType().toString().startsWith("text/x-shellscript"));

        var binary = c.download("cma-agent-linux-amd64");
        assertTrue(binary.getStatusCode().is2xxSuccessful());
        assertEquals("agent-amd64".length(), binary.getHeaders().getContentLength());

        var sha = c.download("cma-agent-linux-amd64.sha256");
        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("agent-amd64".getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected + "  cma-agent\n", new String(((ByteArrayResource) sha.getBody()).getByteArray(),
                StandardCharsets.US_ASCII));
    }

    @Test
    void missingArtifactReturnsAgentDistUnavailable(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("cma-agent-linux-amd64"), "agent-amd64");
        AgentDistributionController c = controller(dir);

        BizException scriptErr = assertThrows(BizException.class, c::installScript);
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, scriptErr.errorCode());
        BizException binErr = assertThrows(BizException.class, () -> c.download("cma-agent-linux-arm64"));
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, binErr.errorCode());
        BizException unknown = assertThrows(BizException.class, () -> c.download("cma-agent-windows-amd64"));
        assertEquals(ErrorCode.NOT_FOUND, unknown.errorCode());
    }

    @Test
    void blankDistDirFallsBackToNodeDist(@TempDir Path dir) throws Exception {
        Resource script = new ByteArrayResource(SCRIPT.getBytes(StandardCharsets.UTF_8));
        AgentDistributionController c = new AgentDistributionController(" ", script);
        // 工作目录下通常没有 node-dist，脚本返回安装包不可用而不是把工作目录当分发目录
        BizException err = assertThrows(BizException.class, c::installScript);
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, err.errorCode());
    }
}
