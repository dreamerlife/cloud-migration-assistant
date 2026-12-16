package com.cma.platform.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 邮件配置，见 docs/ops/configuration.md。
 *
 * @param enabled 是否发送真实邮件；为 false 时只记录日志（私有化未接 SMTP 时的默认行为）
 * @param from    发件人地址
 * @param baseUrl 控制台前端地址，用于拼接邀请链接
 */
@ConfigurationProperties("cma.mail")
public record MailProperties(@DefaultValue("false") boolean enabled, String from, String baseUrl) {

    /** 邀请链接；未配置前端地址时返回相对路径 */
    public String invitationUrl(String token) {
        String path = "/invitations/" + token;
        if (baseUrl == null || baseUrl.isBlank()) {
            return path;
        }
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return trimmed + path;
    }
}
