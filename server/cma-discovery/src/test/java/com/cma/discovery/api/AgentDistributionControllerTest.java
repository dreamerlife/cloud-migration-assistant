package com.cma.discovery.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentDistributionControllerTest {

    private static final String SCRIPT = "#!/usr/bin/env bash\necho agent-install\n";
    private static final String PS1 = "param([string]$Token = \"\")\nWrite-Host 'agent-install'\n";

    private AgentDistributionController controller(Path dir) throws Exception {
        Resource script = new ByteArrayResource(SCRIPT.getBytes(StandardCharsets.UTF_8));
        Resource ps1 = new ByteArrayResource(PS1.getBytes(StandardCharsets.UTF_8));
        return new AgentDistributionController(dir.toString(), script, ps1);
    }

    private void writeAllArtifacts(Path dir) throws Exception {
        Files.writeString(dir.resolve("cma-agent-linux-amd64"), "agent-amd64");
        Files.writeString(dir.resolve("cma-agent-linux-arm64"), "agent-arm64");
        Files.writeString(dir.resolve("cma-agent-windows-amd64.exe"), "agent-windows");
    }

    @Test
    void packagedInstallerChecksTrustBeforeSecretsAndWaitsForAck() throws Exception {
        String ps = new ClassPathResource("com/cma/discovery/api/agent-install.ps1")
                .getContentAsString(StandardCharsets.UTF_8);
        assertFalse(ps.contains("ServerCertificateValidationCallback"));
        int protect = ps.indexOf("Initialize-AgentDirectory $ConfigDir 'config'");
        int digest = ps.indexOf("$caResponse.Headers['X-Content-SHA256']");
        int stop = ps.indexOf("Stop-AgentService", ps.indexOf("$capLines ="));
        int replace = ps.indexOf("Copy-Item -LiteralPath $agentTmp");
        int token = ps.indexOf("WriteAllText($TokenFile");
        int start = ps.indexOf("Start-Service -Name $ServiceName");
        int ack = ps.indexOf("Wait-AgentOnline $OnlineFile");
        assertTrue(protect > 0 && protect < digest && digest < stop && stop < replace && replace < token);
        assertTrue(token < start && start < ack && ack < ps.indexOf("Agent 已上线"));
        assertTrue(ps.contains("GetAccessRules") && ps.contains("AreAccessRulesProtected"));
        assertTrue(ps.contains("Copy-Item -LiteralPath $old -Destination $file"));
    }

    @Test
    void servesInstallScriptsAndArtifacts(@TempDir Path dir) throws Exception {
        writeAllArtifacts(dir);
        AgentDistributionController c = controller(dir);

        var script = c.installScript();
        assertEquals(SCRIPT, script.getBody());
        assertTrue(script.getHeaders().getContentType().toString().startsWith("text/x-shellscript"));

        var ps1 = c.installScriptPs1();
        assertEquals(PS1, ps1.getBody());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(PS1.getBytes(StandardCharsets.UTF_8))), ps1.getHeaders().getFirst("X-Content-SHA256"));
        assertTrue(ps1.getHeaders().getContentType().toString().startsWith("text/plain"));

        var binary = c.download("cma-agent-linux-amd64");
        assertTrue(binary.getStatusCode().is2xxSuccessful());
        assertEquals("agent-amd64".length(), binary.getHeaders().getContentLength());

        var winBinary = c.download("cma-agent-windows-amd64.exe");
        assertTrue(winBinary.getStatusCode().is2xxSuccessful());
        assertEquals("agent-windows".length(), winBinary.getHeaders().getContentLength());

        var sha = c.download("cma-agent-linux-amd64.sha256");
        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("agent-amd64".getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected + "  cma-agent\n", new String(((ByteArrayResource) sha.getBody()).getByteArray(),
                StandardCharsets.US_ASCII));

        var winSha = c.download("cma-agent-windows-amd64.exe.sha256");
        String expectedWin = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("agent-windows".getBytes(StandardCharsets.UTF_8)));
        assertEquals(expectedWin + "  cma-agent\n", new String(((ByteArrayResource) winSha.getBody()).getByteArray(),
                StandardCharsets.US_ASCII));
    }

    @Test
    void missingArtifactReturnsAgentDistUnavailable(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("cma-agent-linux-amd64"), "agent-amd64");
        Files.writeString(dir.resolve("cma-agent-linux-arm64"), "agent-arm64");
        AgentDistributionController c = controller(dir);
        assertEquals(SCRIPT, c.installScript().getBody());
        BizException ps1Err = assertThrows(BizException.class, c::installScriptPs1);
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, ps1Err.errorCode());
        BizException winErr = assertThrows(BizException.class, () -> c.download("cma-agent-windows-amd64.exe"));
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, winErr.errorCode());
        BizException unknown = assertThrows(BizException.class, () -> c.download("cma-agent-plan9-amd64"));
        assertEquals(ErrorCode.NOT_FOUND, unknown.errorCode());
    }

    @Test
    void windowsScriptDoesNotDependOnLinuxBinaries(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("cma-agent-windows-amd64.exe"), "windows");
        AgentDistributionController c = controller(dir);
        assertEquals(PS1, c.installScriptPs1().getBody());
        assertThrows(BizException.class, c::installScript);
    }

    @Test
    void blankDistDirFallsBackToNodeDist(@TempDir Path dir) throws Exception {
        Resource script = new ByteArrayResource(SCRIPT.getBytes(StandardCharsets.UTF_8));
        Resource ps1 = new ByteArrayResource(PS1.getBytes(StandardCharsets.UTF_8));
        AgentDistributionController c = new AgentDistributionController(" ", script, ps1);
        // 工作目录下通常没有 node-dist，脚本返回安装包不可用而不是把工作目录当分发目录
        BizException err = assertThrows(BizException.class, c::installScript);
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, err.errorCode());
        BizException ps1Err = assertThrows(BizException.class, c::installScriptPs1);
        assertEquals(ErrorCode.AGENT_DIST_UNAVAILABLE, ps1Err.errorCode());
    }
}