package com.cma.platform.mail;

/**
 * 邮件发送端口（PJ-03 邀请邮件、后续 C-04 提醒）。
 * 实现：配置了 SMTP 时发送真实邮件；未配置时只记录日志，调用方仍可拿到邀请链接自行转发。
 */
public interface MailSender {

    /** 发送纯文本邮件；发送失败抛出运行时异常，由调用方决定是否降级 */
    void send(String to, String subject, String body);
}
