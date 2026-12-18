package com.cma.platform.mail;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 邮件装配（T1-05）：cma.mail.enabled=true 且存在 SMTP 配置时发送真实邮件，否则只记录日志。
 * 用一个 Bean 按配置选择实现，避免两个候选实现带来的注入歧义。
 */
@Configuration
@EnableConfigurationProperties(MailProperties.class)
public class MailConfig {

    @Bean(name = "cmaMailSender")
    public MailSender mailSender(ObjectProvider<JavaMailSender> javaMailSender, MailProperties properties) {
        JavaMailSender sender = properties.enabled() ? javaMailSender.getIfAvailable() : null;
        return sender == null ? new LoggingMailSender() : new SmtpMailSender(sender, properties);
    }
}
