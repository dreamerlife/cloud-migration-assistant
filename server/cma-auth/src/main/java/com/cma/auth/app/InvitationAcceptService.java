package com.cma.auth.app;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.RefreshTokenStore;
import com.cma.auth.domain.TokenPair;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Invitation;
import com.cma.common.InvitationRepository;
import com.cma.common.TokenDigests;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 接受邀请（T1-05，需求 PJ-03）：客户方成员通过邮箱邀请，首次登录时设置密码。
 * 令牌无效、已使用或已过期时统一返回 40001，不区分具体原因。
 */
@Service
public class InvitationAcceptService {

    private static final String INVALID_INVITATION = "邀请链接无效或已过期";
    private static final int MIN_PASSWORD_LENGTH = 8;

    private final InvitationRepository invitations;
    private final UserAccountRepository accounts;
    private final PasswordVerifier passwordVerifier;
    private final AccessTokenIssuer accessTokens;
    private final RefreshTokenStore refreshTokens;
    private final AuditService auditService;
    private final Clock clock;

    public InvitationAcceptService(InvitationRepository invitations, UserAccountRepository accounts,
                                   PasswordVerifier passwordVerifier, AccessTokenIssuer accessTokens,
                                   RefreshTokenStore refreshTokens, AuditService auditService, Clock clock) {
        this.invitations = invitations;
        this.accounts = accounts;
        this.passwordVerifier = passwordVerifier;
        this.accessTokens = accessTokens;
        this.refreshTokens = refreshTokens;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** 设置密码并直接登录，返回访问令牌与刷新令牌 */
    @Transactional
    public AuthService.LoginResult accept(String token, String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码长度不能少于 " + MIN_PASSWORD_LENGTH + " 位",
                    List.of(new FieldViolation("password", "长度不能少于 " + MIN_PASSWORD_LENGTH + " 位")));
        }
        Instant now = clock.instant();
        Invitation invitation = invitations.findByTokenHash(TokenDigests.sha256Hex(token == null ? "" : token))
                .filter(candidate -> candidate.isUsable(now))
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, INVALID_INVITATION));
        AuthUser user = accounts.findById(invitation.userId(), invitation.tenantId())
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, INVALID_INVITATION));

        String passwordHash = passwordVerifier.encode(password);
        accounts.setPasswordHash(user.id(), user.tenantId(), passwordHash);
        invitations.markAccepted(invitation.id(), now);
        auditService.record(invitation.tenantId(), invitation.userId(), invitation.projectId(),
                AuditActions.INVITATION_ACCEPTED, invitation.email(), Map.of("role", invitation.role().name()));

        AuthUser activated = new AuthUser(user.id(), user.tenantId(), user.email(), user.name(), passwordHash,
                0, null);
        String accessToken = accessTokens.issue(new CmaPrincipal(activated.id(), activated.tenantId(),
                activated.email()));
        String refreshToken = refreshTokens.issue(activated.id(), activated.tenantId());
        return new AuthService.LoginResult(
                new TokenPair(accessToken, refreshToken, accessTokens.accessTokenTtlSeconds()), activated);
    }
}
