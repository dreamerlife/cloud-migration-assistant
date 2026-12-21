package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.node.v1.AgentEnrollRequest;
import com.cma.node.v1.AgentEnrollResponse;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.AgentInstallTokenValidator;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Agent 安装令牌换证（T3-03）：节点经 mTLS 长连接转发 Agent 的换证请求，
 * 控制台校验并消耗安装令牌后用内置 CA 签发 Agent 客户端证书（CN = {@code agent:<host_ip>}），
 * 经同一节点长连接返回 AgentEnrollResponse；私钥始终不离开 Agent 主机。
 */
@Component
public class AgentEnrollRequestHandler implements NodeReportHandler {

    private static final Pattern HOST_PATTERN = Pattern.compile("^[A-Za-z0-9.:_-]{1,128}$");
    private static final int MAX_CSR_LENGTH = 16 * 1024;

    private final AgentInstallTokenValidator tokenValidator;
    private final NodeCertificateAuthority certificateAuthority;
    private final NodeSessionRegistry sessions;
    private final Clock clock;

    public AgentEnrollRequestHandler(AgentInstallTokenValidator tokenValidator,
                                     NodeCertificateAuthority certificateAuthority,
                                     NodeSessionRegistry sessions, Clock clock) {
        this.tokenValidator = tokenValidator;
        this.certificateAuthority = certificateAuthority;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.AGENT_ENROLL_REQUEST;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasAgentEnrollRequest()) {
            return;
        }
        AgentEnrollRequest request = message.getAgentEnrollRequest();
        AgentEnrollResponse.Builder response = AgentEnrollResponse.newBuilder()
                .setRequestId(request.getRequestId());
        String token = request.getToken() == null ? "" : request.getToken().trim();
        String csr = request.getCsrPem() == null ? "" : request.getCsrPem().trim();
        String hostIp = request.getHostIp() == null ? "" : request.getHostIp().trim();
        if (!"collect".equals(node.mode())) {
            response.setOk(false).setError("仅采集节点支持 Agent 接入");
        } else if (token.isEmpty() || csr.isEmpty() || csr.length() > MAX_CSR_LENGTH
                || !HOST_PATTERN.matcher(hostIp).matches()) {
            response.setOk(false).setError("安装令牌或 CSR 无效");
        } else {
            Optional<AgentInstallTokenValidator.Grant> grant =
                    tokenValidator.validateAndConsume(node.tenantId(), node.projectId(), node.id(), token);
            if (grant.isEmpty()) {
                response.setOk(false).setError("安装令牌无效、已过期或已用完");
            } else {
                try {
                    NodeCertificateAuthority.IssuedCertificate issued =
                            certificateAuthority.sign(csr, "agent:" + hostIp, clock.instant());
                    response.setOk(true)
                            .setCertificatePem(issued.certificatePem())
                            .setCaCertificatePem(certificateAuthority.caCertificatePem())
                            .setExpiresAt(issued.expiresAt().getEpochSecond());
                } catch (BizException e) {
                    response.setOk(false).setError(e.getMessage());
                }
            }
        }
        sessions.send(node.id().toString(),
                ConsoleMessage.newBuilder().setAgentEnrollResponse(response.build()).build());
    }
}
