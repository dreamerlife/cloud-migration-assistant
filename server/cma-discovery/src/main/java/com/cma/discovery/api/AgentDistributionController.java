package com.cma.discovery.api;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

/**
 * Agent 安装包分发（免认证，T3-02 / B-05）：一键安装命令先取安装脚本（Linux install.sh / Windows install.ps1），
 * 再由脚本下载与当前控制台同版本的 cma-agent（linux amd64 / arm64、windows amd64）并校验 SHA-256。
 * 二进制随控制台镜像发布（与 cma-node 共用 node-dist 目录），SaaS 与私有化都从控制台获取，不依赖外网。
 */
@RestController
@RequestMapping("/api/v1/public/agents")
public class AgentDistributionController {

    private static final Set<String> ARTIFACTS = Set.of(
            "cma-agent-linux-amd64", "cma-agent-linux-arm64", "cma-agent-windows-amd64.exe");
    private static final String SHA256_SUFFIX = ".sha256";

    private final Path distDir;
    private final String installScript;
    private final String installScriptPs1;

    public AgentDistributionController(
            @Value("${cma.agent.agent-dist-dir:${cma.node-gateway.node-dist-dir:node-dist}}") String distDir,
            @Value("classpath:com/cma/discovery/api/agent-install.sh") Resource script,
            @Value("classpath:com/cma/discovery/api/agent-install.ps1") Resource ps1Script) throws IOException {
        String dir = distDir == null || distDir.isBlank() ? "node-dist" : distDir.trim();
        this.distDir = Path.of(dir).toAbsolutePath().normalize();
        this.installScript = script.getContentAsString(StandardCharsets.UTF_8);
        this.installScriptPs1 = ps1Script.getContentAsString(StandardCharsets.UTF_8);
    }

    /** Linux 一键安装脚本；目标主机用 curl 获取后执行。 */
    @GetMapping("/install.sh")
    public ResponseEntity<String> installScript() {
        requireAllArtifacts();
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "x-shellscript", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .body(installScript);
    }

    /** Windows 一键安装脚本（PowerShell）；目标主机用 Invoke-RestMethod 获取后执行。 */
    @GetMapping("/install.ps1")
    public ResponseEntity<String> installScriptPs1() {
        requireAllArtifacts();
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .body(installScriptPs1);
    }

    private void requireAllArtifacts() {
        for (String artifact : ARTIFACTS) {
            if (!Files.isRegularFile(distDir.resolve(artifact))) {
                throw new BizException(ErrorCode.AGENT_DIST_UNAVAILABLE);
            }
        }
    }

    /** Agent 二进制或其 SHA-256 校验和（`<artifact>.sha256`） */
    @GetMapping("/bin/{artifact}")
    public ResponseEntity<Resource> download(@PathVariable String artifact) throws IOException {
        if (artifact.endsWith(SHA256_SUFFIX)) {
            Path file = requireArtifact(artifact.substring(0, artifact.length() - SHA256_SUFFIX.length()));
            byte[] body = (sha256(file) + "  cma-agent\n").getBytes(StandardCharsets.US_ASCII);
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_PLAIN)
                    .contentLength(body.length)
                    .cacheControl(CacheControl.noStore())
                    .body(new ByteArrayResource(body));
        }
        Path file = requireArtifact(artifact);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(Files.size(file))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + artifact + "\"")
                .cacheControl(CacheControl.noStore())
                .body(new FileSystemResource(file));
    }

    private Path requireArtifact(String artifact) {
        if (!ARTIFACTS.contains(artifact)) {
            throw new BizException(ErrorCode.NOT_FOUND);
        }
        Path file = distDir.resolve(artifact).normalize();
        if (!Files.isRegularFile(file)) {
            throw new BizException(ErrorCode.AGENT_DIST_UNAVAILABLE);
        }
        return file;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
