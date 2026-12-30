package com.cma.auth.app;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.AccountActivation;
import com.cma.auth.domain.AccountActivationRepository;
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
import java.util.Optional;

/**
 * 设置密码并直接登录（T1-05）：同时接受两类一次性令牌——
 * 项目成员邀请（invitation，客户方成员首次登录）与账号激活（account_activation，管理员开通的租户管理员/服务方账号）。
 * 令牌无效、已使用、已撤销或已过期时统一返回 40001，不区分具体原因。
 */
@Service
public class InvitationAcceptService {

    private static final String INVALID_INVITATION = "邀请链接无效或已过期";
    private static final int MIN_PASSWORD_LENGTH = 8;

    private final InvitationRepository invitations;
    private final AccountActivationRepository activations;
    private final UserAccountRepository accounts;
    private final PasswordVerifier passwordVerifier;
    private final AccessTokenIssuer accessTokens;
    private final RefreshTokenStore refreshTokens;
    private final AuditService auditService;
    private final Clock clock;

    public InvitationAcceptService(InvitationRepository invitations, AccountActivationRepository activations,
                                   UserAccountRepository accounts, PasswordVerifier passwordVerifier,
                                   AccessTokenIssuer accessTokens, RefreshTokenStore refreshTokens,
                                   AuditService auditService, Clock clock) {
        this.invitations = invitations;
        this.activations = activations;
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
        String tokenHash = TokenDigests.sha256Hex(token == null ? "" : token);
        Optional<Invitation> invitation = invitations.findByTokenHash(tokenHash)
                .filter(candidate -> candidate.isUsable(now));
        if (invitation.isPresent()) {
            return acceptProjectInvitation(invitation.get(), password, now);
        }
        AccountActivation activation = activations.findByTokenHash(tokenHash)
                .filter(candidate -> candidate.isUsable(now))
                .orElseThrow(this::invalidInvitation);
        return acceptAccountActivation(activation, password, now);
    }

    private AuthService.LoginResult acceptProjectInvitation(Invitation invitation, String password, Instant now) {
        AuthUser user = accounts.findById(invitation.userId(), invitation.tenantId())
                .orElseThrow(this::invalidInvitation);
        String passwordHash = setFirstPassword(user, password, true);
        if (invitations.markAccepted(user.tenantId(), user.id(), invitation.id(), now) != 1) {
            throw invalidInvitation();
        }
        revokeOtherLinks(user, now);
        auditService.record(invitation.tenantId(), invitation.userId(), invitation.projectId(),
                AuditActions.INVITATION_ACCEPTED, invitation.email(), Map.of("role", invitation.role().name()));
        return loginResult(user, passwordHash);
    }

    private AuthService.LoginResult acceptAccountActivation(AccountActivation activation, String password,
                                                            Instant now) {
        AuthUser user = accounts.findById(activation.userId(), activation.tenantId())
                .orElseThrow(this::invalidInvitation);
        String passwordHash = setFirstPassword(user, password, false);
        if (activations.markAccepted(user.tenantId(), user.id(), activation.id(), now) != 1) {
            throw invalidInvitation();
        }
        revokeOtherLinks(user, now);
        auditService.record(user.tenantId(), user.id(), null, AuditActions.ACCOUNT_ACTIVATED, user.email(),
                Map.of("adminLevel", user.adminLevel() == null ? "NONE" : user.adminLevel().name()));
        return loginResult(user, passwordHash);
    }

    // 首次密码条件更新与令牌消费在同一事务内，任何一步失败均回滚。
    private String setFirstPassword(AuthUser user, String password, boolean customerInvitation) {
        if (user.customerAccount() != customerInvitation || user.passwordHash() != null) {
            throw invalidInvitation();
        }
        String hash = passwordVerifier.encode(password);
        if (!accounts.setPasswordHash(user.id(), user.tenantId(), hash)) {
            throw invalidInvitation();
        }
        return hash;
    }

    private void revokeOtherLinks(AuthUser user, Instant now) {
        invitations.revokeActive(user.tenantId(), user.id(), now);
        activations.revokeActive(user.tenantId(), user.id(), now);
    }

    private AuthService.LoginResult loginResult(AuthUser user, String passwordHash) {
        AuthUser activated = new AuthUser(user.id(), user.tenantId(), user.email(), user.name(), passwordHash,
                0, null, user.adminLevel(), user.customerAccount());
        String accessToken = accessTokens.issue(new CmaPrincipal(activated.id(), activated.tenantId(),
                activated.email()));
        String refreshToken = refreshTokens.issue(activated.id(), activated.tenantId());
        return new AuthService.LoginResult(
                new TokenPair(accessToken, refreshToken, accessTokens.accessTokenTtlSeconds()), activated);
    }

    private BizException invalidInvitation() {
        return new BizException(ErrorCode.BAD_REQUEST, INVALID_INVITATION);
    }
}
