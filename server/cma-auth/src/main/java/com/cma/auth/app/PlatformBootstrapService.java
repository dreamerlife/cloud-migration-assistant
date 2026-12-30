package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.auth.domain.PasswordVerifier;
import com.cma.auth.domain.Tenant;
import com.cma.auth.domain.TenantRepository;
import com.cma.common.AdminLevel;
import com.cma.common.Ids;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 首次部署平台管理员 Bootstrap（幂等）：
 * 已存在任何平台管理员时跳过；未配置邮箱+密码时不创建；配置完整时创建/复用平台保留租户并创建平台管理员。
 * 密码只经环境变量传入并立即 BCrypt 编码，不落日志；初始化完成后应移除这两个环境变量。
 */
@Service
public class PlatformBootstrapService {

    private static final int MIN_PASSWORD_LENGTH = 8;

    private final TenantRepository tenants;
    private final AdminAccountRepository accounts;
    private final PasswordVerifier passwordVerifier;
    private final AuditService audit;
    private final Clock clock;

    public PlatformBootstrapService(TenantRepository tenants, AdminAccountRepository accounts,
                                    PasswordVerifier passwordVerifier, AuditService audit, Clock clock) {
        this.tenants = tenants;
        this.accounts = accounts;
        this.passwordVerifier = passwordVerifier;
        this.audit = audit;
        this.clock = clock;
    }

    public enum Outcome {
        /** 本次创建了平台管理员 */
        CREATED,
        /** 已存在平台管理员，跳过 */
        EXISTS,
        /** 未配置引导邮箱与密码 */
        NOT_CONFIGURED,
        /** 只配置了邮箱或密码之一 */
        INCOMPLETE
    }

    @Transactional
    public Outcome ensurePlatformAdmin(String rawEmail, String rawPassword, String rawName) {
        if (accounts.findPlatformAdmin().isPresent()) {
            return Outcome.EXISTS;
        }
        boolean hasEmail = rawEmail != null && !rawEmail.isBlank();
        boolean hasPassword = rawPassword != null && !rawPassword.isBlank();
        if (!hasEmail && !hasPassword) {
            return Outcome.NOT_CONFIGURED;
        }
        if (!hasEmail || !hasPassword) {
            return Outcome.INCOMPLETE;
        }
        String email = AdminInputs.email(rawEmail, "platformAdminEmail");
        if (rawPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("平台管理员 bootstrap 密码长度不能少于 " + MIN_PASSWORD_LENGTH + " 位");
        }
        String name = rawName == null || rawName.isBlank()
                ? "平台管理员" : AdminInputs.requiredName(rawName, "platformAdminName", 64);
        Instant now = clock.instant();
        Tenant platform = tenants.findPlatformTenant().orElse(null);
        if (platform == null) {
            Tenant candidate = new Tenant(Ids.uuidv7(), "平台管理", Tenant.KIND_PLATFORM, now);
            platform = tenants.insert(candidate)
                    ? candidate
                    : tenants.findPlatformTenant().orElseThrow(() ->
                            new IllegalStateException("无法创建或解析平台保留租户"));
        }
        UUID adminId = Ids.uuidv7();
        String passwordHash = passwordVerifier.encode(rawPassword);
        AdminAccountRepository.AdminAccount admin = new AdminAccountRepository.AdminAccount(
                adminId, platform.id(), email, name, AdminLevel.PLATFORM_ADMIN, true, now, false);
        if (!accounts.insert(admin, passwordHash)) {
            if (accounts.findPlatformAdmin().isPresent()) {
                return Outcome.EXISTS;
            }
            throw new IllegalStateException("平台管理员创建失败：邮箱已存在");
        }
        audit.record(platform.id(), adminId, null, AuditActions.PLATFORM_ADMIN_BOOTSTRAP, email,
                Map.of("tenantId", platform.id().toString()));
        return Outcome.CREATED;
    }
}
