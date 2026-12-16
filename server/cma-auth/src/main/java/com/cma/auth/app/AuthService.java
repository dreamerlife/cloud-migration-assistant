package com.cma.auth.app;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.auth.domain.LoginPolicy;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.RefreshTokenStore;
import com.cma.auth.domain.TokenPair;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 账号与登录用例（T1-01，需求 PJ-03）：
 * 用户名密码登录（BCrypt）、访问令牌 15 分钟 + 刷新令牌 7 天、连续 5 次失败锁定 15 分钟。
 * 只编排领域规则与端口，不直接依赖数据库、Redis 与 JWT 实现。
 */
@Service
public class AuthService {

    private static final String BAD_CREDENTIALS = "邮箱或密码不正确";
    private static final String INVALID_REFRESH = "刷新令牌无效或已过期";

    private final UserAccountRepository repository;
    private final PasswordVerifier passwordVerifier;
    private final AccessTokenIssuer accessTokens;
    private final RefreshTokenStore refreshTokens;
    private final LoginPolicy policy;
    private final AuditService auditService;
    private final Clock clock;

    public AuthService(UserAccountRepository repository, PasswordVerifier passwordVerifier,
                       AccessTokenIssuer accessTokens, RefreshTokenStore refreshTokens,
                       LoginPolicy policy, AuditService auditService, Clock clock) {
        this.repository = repository;
        this.passwordVerifier = passwordVerifier;
        this.accessTokens = accessTokens;
        this.refreshTokens = refreshTokens;
        this.policy = policy;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * 登录。邮箱在租户内唯一，跨租户可能重名：命中多个租户时必须显式指定 tenantId。
     * 账号不存在与密码错误返回同一提示，避免暴露账号是否存在。
     */
    public LoginResult login(String email, String password, UUID tenantId) {
        List<AuthUser> candidates = repository.findByEmail(normalize(email));
        if (candidates.isEmpty()) {
            throw badCredentials();
        }
        AuthUser user = resolveTenant(candidates, tenantId);
        Instant now = clock.instant();
        if (policy.isLocked(user.lockedUntil(), now)) {
            auditLogin(user, AuditActions.LOGIN_FAILED, "locked");
            throw new BizException(ErrorCode.ACCOUNT_LOCKED);
        }
        if (user.passwordHash() == null || !passwordVerifier.matches(password, user.passwordHash())) {
            LoginPolicy.Attempt attempt = policy.onFailure(user.failedAttempts(), now);
            repository.recordFailure(user.id(), attempt.failedAttempts(), attempt.lockedUntil());
            auditLogin(user, AuditActions.LOGIN_FAILED, attempt.locked() ? "locked" : "bad-credentials");
            throw attempt.locked() ? new BizException(ErrorCode.ACCOUNT_LOCKED) : badCredentials();
        }
        repository.resetFailures(user.id());
        auditLogin(user, AuditActions.LOGIN_SUCCESS, "ok");
        return new LoginResult(issueTokens(user), user);
    }

    /** 刷新访问令牌：旧刷新令牌一次性消费（轮换），账号已锁定时拒绝 */
    public LoginResult refresh(String refreshToken) {
        RefreshTokenStore.Session session = refreshTokens.consume(refreshToken)
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED, INVALID_REFRESH));
        AuthUser user = repository.findById(session.userId(), session.tenantId())
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED, INVALID_REFRESH));
        if (policy.isLocked(user.lockedUntil(), clock.instant())) {
            throw new BizException(ErrorCode.ACCOUNT_LOCKED);
        }
        return new LoginResult(issueTokens(user), user);
    }

    /** 退出登录：吊销刷新令牌；访问令牌无状态，最长 15 分钟后自然失效 */
    public void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken);
    }

    /** 当前登录用户；令牌有效但账号已不存在时按未登录处理 */
    public AuthUser currentUser(CmaPrincipal principal) {
        return repository.findById(principal.userId(), principal.tenantId())
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED));
    }

    private AuthUser resolveTenant(List<AuthUser> candidates, UUID tenantId) {
        if (candidates.size() > 1 && tenantId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该邮箱存在于多个租户，请指定租户",
                    List.of(new FieldViolation("tenantId", "不能为空")));
        }
        if (tenantId == null) {
            return candidates.get(0);
        }
        return candidates.stream()
                .filter(candidate -> candidate.tenantId().equals(tenantId))
                .findFirst()
                .orElseThrow(this::badCredentials);
    }

    /** 登录审计（PRD 第 4 章）：登录时尚未建立租户上下文，显式传入租户与操作人 */
    private void auditLogin(AuthUser user, String action, String result) {
        auditService.record(user.tenantId(), user.id(), null, action, user.email(), Map.of("result", result));
    }

    private TokenPair issueTokens(AuthUser user) {
        String accessToken = accessTokens.issue(new CmaPrincipal(user.id(), user.tenantId(), user.email()));
        String refreshToken = refreshTokens.issue(user.id(), user.tenantId());
        return new TokenPair(accessToken, refreshToken, accessTokens.accessTokenTtlSeconds());
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private BizException badCredentials() {
        return new BizException(ErrorCode.UNAUTHORIZED, BAD_CREDENTIALS);
    }

    /** 登录结果：令牌对与账号信息 */
    public record LoginResult(TokenPair tokens, AuthUser user) {}
}
