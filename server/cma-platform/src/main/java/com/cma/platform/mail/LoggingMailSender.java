package com.cma.platform.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 未配置 SMTP 时的降级实现：只记录日志，不发送邮件。
 * 邀请链接由接口返回给项目经理，可手工转发；日志不记录完整链接，避免泄露令牌。
 */
public class LoggingMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingMailSender.class);

    @Override
    public boolean send(String to, String subject, String body) {
        log.info("邮件未发送（未配置 SMTP）：to={}, subject={}, bodyLength={}", to, subject,
                body == null ? 0 : body.length());
        return false;
    }
}
