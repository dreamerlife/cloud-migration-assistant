package com.cma.platform.mail;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 邮件装配：按配置选择 SMTP 或只记录日志的实现 */
class MailConfigTest {

    private static ObjectProvider<JavaMailSender> provider(JavaMailSender sender) {
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        return provider;
    }

    @Test
    void usesSmtpWhenEnabledAndSenderAvailable() {
        MailProperties properties = new MailProperties(true, "noreply@example.com", "https://console.example.com");

        MailSender sender = new MailConfig().mailSender(provider(mock(JavaMailSender.class)), properties);

        assertInstanceOf(SmtpMailSender.class, sender);
        org.junit.jupiter.api.Assertions.assertTrue(sender.send("u@example.com", "subject", "body"));
    }

    @Test
    void fallsBackToLoggingWhenDisabled() {
        MailProperties properties = new MailProperties(false, null, null);

        MailSender sender = new MailConfig().mailSender(provider(mock(JavaMailSender.class)), properties);

        assertInstanceOf(LoggingMailSender.class, sender);
        org.junit.jupiter.api.Assertions.assertFalse(sender.send("u@example.com", "subject", "body"));
    }

    @Test
    void fallsBackToLoggingWhenNoSmtpConfigured() {
        MailProperties properties = new MailProperties(true, null, null);

        MailSender sender = new MailConfig().mailSender(provider(null), properties);

        assertInstanceOf(LoggingMailSender.class, sender);
        org.junit.jupiter.api.Assertions.assertFalse(sender.send("u@example.com", "subject", "body"));
    }

    @Test
    void buildsInvitationUrl() {
        assertEquals("/invitations/t", new MailProperties(false, null, null).invitationUrl("t"));
        assertEquals("https://console.example.com/invitations/t",
                new MailProperties(false, null, "https://console.example.com/").invitationUrl("t"));
    }
}
