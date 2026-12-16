package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.common.TokenDigests;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeDirectory;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRegistrationToken;
import com.cma.nodegateway.domain.NodeRegistrationTokenRepository;
import com.cma.nodegateway.domain.NodeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * 节点注册（T1-08，架构 7.3）：控制台生成 24 小时单次有效的注册令牌，
 * 节点提交 CSR 换取 mTLS 证书；私钥在节点生成，不经过控制台。
 */
@Service
public class NodeRegistrationService {

    private final NodeRegistrationTokenRepository tokens;
    private final NodeRepository nodes;
    private final NodeDirectory directory;
    private final NodeCertificateAuthority certificateAuthority;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public NodeRegistrationService(NodeRegistrationTokenRepository tokens, NodeRepository nodes,
                                   NodeDirectory directory, NodeCertificateAuthority certificateAuthority,
                                   TransactionTemplate transactions, Clock clock) {
        this.tokens = tokens;
        this.nodes = nodes;
        this.directory = directory;
        this.certificateAuthority = certificateAuthority;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** 生成注册令牌；明文只在此处返回一次，仓储只保存摘要 */
    public CreatedToken createToken(UUID tenantId, UUID projectId, String mode, UUID createdBy) {
        Instant now = clock.instant();
        String plain = TokenDigests.randomToken();
        NodeRegistrationToken token = new NodeRegistrationToken(Ids.uuidv7(), tenantId, projectId, mode,
                now.plus(NodeRegistrationToken.TTL), null, createdBy, now);
        tokens.insert(token, TokenDigests.sha256Hex(plain));
        return new CreatedToken(plain, token);
    }

    /**
     * 令牌换证书：校验令牌有效且未被使用，签发节点证书并落库节点记录。
     * 令牌无效、已使用或已过期统一返回 40001，不区分具体原因。
     *
     * <p>注册接口免认证、没有租户上下文。任务 #14 启用 FORCE ROW LEVEL SECURITY 后，
     * 必须先按令牌建立租户上下文再开始事务——连接是在事务开始时取出的，取出时即写入
     * {@code app.tenant_id}，所以不能用 {@code @Transactional} 包住整个方法。
     */
    public Registration register(String plainToken, String name, String csrPem) {
        Instant now = clock.instant();
        String hash = TokenDigests.sha256Hex(plainToken == null ? "" : plainToken);
        NodeRegistrationToken token = tokens.findByTokenHash(hash)
                .filter(candidate -> candidate.isUsable(now))
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, INVALID_TOKEN));
        UUID nodeId = Ids.uuidv7();
        return TenantContext.callAs(token.tenantId().toString(), token.createdBy().toString(),
                () -> transactions.execute(status -> {
                    if (!tokens.markUsed(hash, now)) {
                        throw new BizException(ErrorCode.BAD_REQUEST, INVALID_TOKEN);
                    }
                    NodeCertificateAuthority.IssuedCertificate certificate =
                            certificateAuthority.sign(csrPem, nodeId.toString(), now);
                    NodeRecord node = new NodeRecord(nodeId, token.tenantId(), token.projectId(), token.mode(), name,
                            null, certificate.serial(), certificate.expiresAt(), now, null, 0, null);
                    nodes.insert(node);
                    directory.register(nodeId, token.tenantId());
                    return new Registration(node, certificate.certificatePem(),
                            certificateAuthority.caCertificatePem());
                }));
    }

    private static final String INVALID_TOKEN = "注册令牌无效或已过期";

    /** 生成的令牌：明文与令牌记录 */
    public record CreatedToken(String token, NodeRegistrationToken record) {}

    /** 注册结果：节点记录、节点证书与 CA 证书 */
    public record Registration(NodeRecord node, String certificatePem, String caCertificatePem) {}
}
