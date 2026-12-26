package com.cma.nodegateway.api;

import com.cma.common.TokenDigests;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 接入信任根分发（免认证，T3-03）：Agent 安装脚本下载 CA 证书用于校验采集节点服务端证书，
 * 以及 Agent 换证后校验证书链。只返回 CA 公钥证书（PEM），不含私钥。
 */
@RestController
@RequestMapping("/api/v1/public/agents")
public class AgentEnrollmentController {

    private final NodeCertificateAuthority certificateAuthority;

    public AgentEnrollmentController(NodeCertificateAuthority certificateAuthority) {
        this.certificateAuthority = certificateAuthority;
    }

    @GetMapping(value = "/ca.crt", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> caCertificate() {
        String pem = certificateAuthority.caCertificatePem();
        return ResponseEntity.ok()
                .header("X-Content-SHA256", TokenDigests.sha256Hex(pem))
                .contentType(MediaType.TEXT_PLAIN)
                .cacheControl(CacheControl.noStore())
                .body(pem);
    }
}
