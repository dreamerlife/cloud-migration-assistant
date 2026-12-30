package com.cma.auth.app;

import com.cma.auth.domain.AccountActivation;
import com.cma.auth.domain.AccountActivationRepository;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.TokenDigests;
import com.cma.platform.mail.MailProperties;
import com.cma.platform.mail.MailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * 账号激活令牌签发（平台管理员创建租户管理员、租户管理员开通服务方账号、重发激活）：
 * 每次签发先撤销该账号未消费的旧令牌，生成 32 字节随机令牌并只保存 SHA-256 摘要，7 天有效、一次性。
 * 邮件发送失败不回滚令牌：激活链接随接口返回，由管理员手工转发。
 */
@Service
public class AccountActivationService {

    private static final Logger log = LoggerFactory.getLogger(AccountActivationService.class);
    private static final Duration ACTIVATION_TTL = Duration.ofDays(7);
    private static final String ACTIVATION_SUBJECT = "云迁移助手：账号激活";

    private final AccountActivationRepository activations;
    private final MailSender mailSender;
    private final MailProperties mailProperties;
    private final Clock clock;

    public AccountActivationService(AccountActivationRepository activations, MailSender mailSender,
                                    MailProperties mailProperties, Clock clock) {
        this.activations = activations;
        this.mailSender = mailSender;
        this.mailProperties = mailProperties;
        this.clock = clock;
    }

    /** 签发并发送激活链接；返回值同时给出链接与邮件是否发送成功 */
    public Delivery issueAndSend(UUID tenantId, UUID userId, String email, String name, UUID createdBy) {
        Instant now = clock.instant();
        activations.revokeActive(tenantId, userId, now);
        String token = TokenDigests.randomToken();
        AccountActivation activation = new AccountActivation(Ids.uuidv7(), tenantId, userId, email,
                now.plus(ACTIVATION_TTL), null, null);
        if (!activations.insert(activation, TokenDigests.sha256Hex(token), createdBy)) {
            throw new BizException(ErrorCode.CONFLICT, "激活链接生成冲突，请重试");
        }
        String url = mailProperties.invitationUrl(token);
        boolean mailSent = sendMail(tenantId, email, name, url);
        return new Delivery(url, mailSent);
    }

    private boolean sendMail(UUID tenantId, String email, String name, String url) {
        try {
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                return false;
            }
            return mailSender.send(email, ACTIVATION_SUBJECT, """
                    您好%s，您的云迁移助手账号已开通，租户标识为 %s，请打开以下链接设置密码并登录（7 天内有效）：
                    %s
                    """.formatted(name == null || name.isBlank() ? "" : " " + name, tenantId, url));
        } catch (RuntimeException e) {
            log.warn("账号激活邮件发送失败，请由管理员手工转发激活链接");
            return false;
        }
    }

    /** 激活链接签发结果：activationUrl 含明文令牌，不得写入日志或审计详情 */
    public record Delivery(String activationUrl, boolean mailSent) {}
}
