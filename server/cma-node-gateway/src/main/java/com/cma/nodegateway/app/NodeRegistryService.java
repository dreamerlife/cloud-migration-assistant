package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeDirectory;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeRepository;
import com.cma.nodegateway.domain.NodeUploadLedger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 已注册节点的长连接处理（T1-08）：握手鉴权、心跳落库、按序号幂等分发上报、证书续签。
 * 节点身份来自 mTLS 客户端证书的 CN，必须与 Hello 中的 node_id 一致。
 */
@Service
public class NodeRegistryService {

    private final NodeRepository nodes;
    private final NodeDirectory directory;
    private final NodeUploadLedger ledger;
    private final NodeCertificateAuthority certificateAuthority;
    private final List<NodeReportHandler> handlers;
    private final Clock clock;

    private static final Pattern ADVERTISE_ADDR = Pattern.compile(
            "^[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?:[0-9]{1,5}$");

    public NodeRegistryService(NodeRepository nodes, NodeDirectory directory, NodeUploadLedger ledger,
                               NodeCertificateAuthority certificateAuthority, List<NodeReportHandler> handlers,
                               Clock clock) {
        this.nodes = nodes;
        this.directory = directory;
        this.ledger = ledger;
        this.certificateAuthority = certificateAuthority;
        this.handlers = handlers == null ? List.of() : List.copyOf(handlers);
        this.clock = clock;
    }

    /**
     * 握手前解析节点所属租户（任务 #14）：{@code node} 表强制行级安全后，无租户上下文时查不到行，
     * 因此先从表自身不启用行级安全的节点目录解析租户，由调用方建立上下文后再调用 {@link #authenticate}。
     * 先校验证书 CN 与 node_id 一致，避免通过错误码区分「节点存在」与「节点不存在」。
     */
    public UUID resolveTenant(String commonName, String nodeId) {
        requireCertificateMatchesNode(commonName, nodeId);
        UUID id = parseNodeId(nodeId);
        return directory.findTenantId(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "节点未注册"));
    }

    /** 握手：证书 CN 必须等于 node_id，节点必须已注册且未注销（调用前须已建立该节点的租户上下文） */
    public NodeRecord authenticate(String commonName, String nodeId) {
        requireCertificateMatchesNode(commonName, nodeId);
        NodeRecord node = nodes.findById(parseNodeId(nodeId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "节点未注册"));
        if (node.isRevoked()) {
            throw new BizException(ErrorCode.FORBIDDEN, "节点已注销");
        }
        return node;
    }

    /** 仅在控制台已经装配采样状态处理器时接受能力协商。 */
    public boolean supportsSampling() {
        return handlers.stream().anyMatch(handler -> handler.supports(NodeMessage.BodyCase.SAMPLING_REPORT));
    }

    /** 心跳或任意上行消息：刷新最后活跃时间与版本 */
    public void touch(NodeRecord node, String version) {
        nodes.touch(node.id(), node.tenantId(), clock.instant(), version);
    }

    /**
     * 握手 Hello 上报的 Agent 接入地址：未上报或空值保持原有值不变，非空时校验 host:port 格式后持久化。
     * 供控制台生成一键安装命令时按节点预填。
     */
    public void updateAgentAdvertiseAddr(NodeRecord node, String rawAddress) {
        if (rawAddress == null || rawAddress.isBlank()) {
            return;
        }
        String address = rawAddress.trim();
        if (!validAdvertiseAddr(address)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "Agent 接入地址格式不正确");
        }
        if (address.equals(node.agentAdvertiseAddr())) {
            return;
        }
        nodes.updateAgentAdvertiseAddr(node.id(), node.tenantId(), address);
    }

    static boolean validAdvertiseAddr(String address) {
        if (address == null || !ADVERTISE_ADDR.matcher(address).matches()) {
            return false;
        }
        int colon = address.lastIndexOf(':');
        try {
            int port = Integer.parseInt(address.substring(colon + 1));
            return port >= 1 && port <= 65535;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 按序号幂等接收上报：序号首次入账才分发到处理器，重复序号直接跳过（调用方仍回复 Ack）。
     * 账本入账、序号推进与业务写入在同一事务内，处理器失败时节点可重传。
     *
     * @return 是否已处理（重复序号返回 false）
     */
    @Transactional
    public boolean accept(NodeRecord node, NodeMessage message) {
        long seq = message.getSeq();
        if (seq > 0) {
            if (!ledger.record(node.id(), node.tenantId(), seq, message.getBodyCase().name())) {
                return false;
            }
            nodes.advanceSeq(node.id(), node.tenantId(), seq);
        }
        NodeMessage.BodyCase body = message.getBodyCase();
        for (NodeReportHandler handler : handlers) {
            if (handler.supports(body)) {
                handler.handle(node, message);
            }
        }
        return true;
    }

    /** 证书续签：节点在到期前 30 天内提交 CSR，控制台签发新证书并更新到期时间 */
    @Transactional
    public NodeCertificateAuthority.IssuedCertificate renew(NodeRecord node, String csrPem) {
        NodeCertificateAuthority.IssuedCertificate certificate =
                certificateAuthority.sign(csrPem, node.id().toString(), clock.instant());
        nodes.updateCertificate(node.id(), node.tenantId(), certificate.serial(), certificate.expiresAt());
        return certificate;
    }

    /** CA 证书（PEM），随续签响应下发 */
    public String caCertificatePem() {
        return certificateAuthority.caCertificatePem();
    }

    private static void requireCertificateMatchesNode(String commonName, String nodeId) {
        if (commonName == null || commonName.isBlank() || !commonName.equals(nodeId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "客户端证书与节点标识不一致");
        }
    }

    private static UUID parseNodeId(String nodeId) {
        try {
            return UUID.fromString(nodeId);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "节点标识格式非法");
        }
    }
}
