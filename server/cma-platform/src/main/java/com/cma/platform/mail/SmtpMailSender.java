package com.cma.platform.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

/** SMTP 邮件发送，主机与账号见 spring.mail.* */
public class SmtpMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpMailSender.class);

    private final JavaMailSender mailSender;
    private final MailProperties properties;

    public SmtpMailSender(JavaMailSender mailSender, MailProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    @Override
    public boolean send(String to, String subject, String body) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (properties.from() != null && !properties.from().isBlank()) {
            message.setFrom(properties.from());
        }
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        mailSender.send(message);
        log.info("mail sent to {}", to);
        return true;
    }
}
