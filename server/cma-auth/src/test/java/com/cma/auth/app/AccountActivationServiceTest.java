package com.cma.auth.app;

import com.cma.auth.domain.AccountActivation;
import com.cma.auth.domain.AccountActivationRepository;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TokenDigests;
import com.cma.platform.mail.MailProperties;
import com.cma.platform.mail.MailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 账号激活令牌签发：撤销旧令牌、只存摘要、7 天有效、邮件失败不阻断 */
@ExtendWith(MockitoExtension.class)
class AccountActivationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();

    @Mock
    private AccountActivationRepository activations;
    @Mock
    private MailSender mailSender;

    private AccountActivationService service;

    @BeforeEach
    void setUp() {
        service = new AccountActivationService(activations, mailSender,
                new MailProperties(true, null, "https://console.example.com"), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void issuesHashedSevenDayTokenAndSendsMail() {
        when(activations.insert(any(AccountActivation.class), anyString(), eq(ACTOR))).thenReturn(true);

        when(mailSender.send(eq("e@example.com"), anyString(), anyString())).thenReturn(true);
        AccountActivationService.Delivery delivery = service.issueAndSend(TENANT, USER, "e@example.com", "工程师",
                ACTOR);

        verify(activations).revokeActive(TENANT, USER, NOW);
        ArgumentCaptor<AccountActivation> activation = ArgumentCaptor.forClass(AccountActivation.class);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(activations).insert(activation.capture(), hash.capture(), eq(ACTOR));
        assertEquals(NOW.plusSeconds(7 * 24 * 3600), activation.getValue().expiresAt());
        String token = delivery.activationUrl().substring(delivery.activationUrl().lastIndexOf('/') + 1);
        assertEquals(TokenDigests.sha256Hex(token), hash.getValue());
        assertFalse(hash.getValue().contains(token), "库中只保存摘要");
        assertTrue(delivery.activationUrl().startsWith("https://console.example.com/invitations/"));
        assertTrue(delivery.mailSent());
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mailSender).send(eq("e@example.com"), anyString(), body.capture());
        assertTrue(body.getValue().contains(TENANT.toString()));
        assertTrue(body.getValue().contains(delivery.activationUrl()));
    }

    @Test
    void mailFailureStillReturnsLink() {
        when(activations.insert(any(AccountActivation.class), anyString(), eq(ACTOR))).thenReturn(true);
        doThrow(new RuntimeException("smtp down")).when(mailSender).send(anyString(), anyString(), anyString());

        AccountActivationService.Delivery delivery = service.issueAndSend(TENANT, USER, "e@example.com", "工程师",
                ACTOR);

        assertFalse(delivery.mailSent());
        assertTrue(delivery.activationUrl().contains("/invitations/"));
    }

    @Test
    void concurrentTokenConflictReturnsConflict() {
        when(activations.insert(any(AccountActivation.class), anyString(), eq(ACTOR))).thenReturn(false);

        BizException e = assertThrows(BizException.class, () ->
                service.issueAndSend(TENANT, USER, "e@example.com", "工程师", ACTOR));

        assertEquals(ErrorCode.CONFLICT.code(), e.code());
    }

    @Test
    void noPublicBaseDoesNotSendRelativeLink() {
        when(activations.insert(any(AccountActivation.class), anyString(), eq(ACTOR))).thenReturn(true);
        var local = new AccountActivationService(activations, mailSender,
                new MailProperties(true, null, ""), Clock.fixed(NOW, ZoneOffset.UTC));
        var result = local.issueAndSend(TENANT, USER, "u@example.com", "用户", ACTOR);
        assertFalse(result.mailSent());
        assertTrue(result.activationUrl().startsWith("/invitations/"));
        org.mockito.Mockito.verifyNoInteractions(mailSender);
    }
}
