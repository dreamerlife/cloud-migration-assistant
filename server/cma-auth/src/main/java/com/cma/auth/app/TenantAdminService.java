package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 租户管理员用例：在本租户内开通服务方账号、查看本租户账号、重发未激活账号的激活链接。
 * 租户只取自登录主体（由控制器传入 principal.tenantId），不接受客户端指定 tenantId。
 * 开通账号不分配项目角色；项目角色仍由项目经理在项目设置中邀请时指定。
 */
@Service
public class TenantAdminService {

    private final AdminAccountRepository accounts;
    private final AccountActivationService activations;
    private final AuditService audit;
    private final Clock clock;

    public TenantAdminService(AdminAccountRepository accounts, AccountActivationService activations,
                              AuditService audit, Clock clock) {
        this.accounts = accounts;
        this.activations = activations;
        this.audit = audit;
        this.clock = clock;
    }

    public List<AdminAccountRepository.AdminAccount> listAccounts(UUID tenantId) {
        return accounts.listByTenant(tenantId);
    }

    /** 在本租户内开通服务方账号（待激活），签发激活令牌并写审计；邮件失败不回滚 */
    @Transactional
    public CreatedAccount createServiceAccount(UUID tenantId, UUID actor, String rawEmail, String rawName) {
        String email = AdminInputs.email(rawEmail, "email");
        String name = AdminInputs.requiredName(rawName, "name", 64);
        if (accounts.findByEmail(tenantId, email).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, "该邮箱账号已存在");
        }
        Instant now = clock.instant();
        UUID userId = Ids.uuidv7();
        AdminAccountRepository.AdminAccount account = new AdminAccountRepository.AdminAccount(
                userId, tenantId, email, name, null, false, now);
        if (!accounts.insert(account, null)) {
            throw new BizException(ErrorCode.CONFLICT, "该邮箱账号已存在");
        }
        AccountActivationService.Delivery delivery =
                activations.issueAndSend(tenantId, userId, email, name, actor);
        audit.record(tenantId, actor, null, AuditActions.ACCOUNT_CREATE, userId.toString(),
                Map.of("tenantId", tenantId.toString(), "email", email, "adminLevel", "NONE"));
        return new CreatedAccount(account, delivery.activationUrl(), delivery.mailSent());
    }

    /** 重发服务方账号激活链接：撤销旧令牌，仅本租户未激活且非平台管理员的账号可重发 */
    @Transactional
    public AccountActivationService.Delivery resendAccountActivation(UUID tenantId, UUID actor, UUID userId) {
        AdminAccountRepository.AdminAccount account = accounts.findById(userId, tenantId)
                .filter(candidate -> candidate.adminLevel() != AdminLevel.PLATFORM_ADMIN)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账号不存在"));
        if (account.activated()) {
            throw new BizException(ErrorCode.CONFLICT, "账号已激活，无需重发激活链接");
        }
        AccountActivationService.Delivery delivery =
                activations.issueAndSend(tenantId, userId, account.email(), account.name(), actor);
        audit.record(tenantId, actor, null, AuditActions.ACTIVATION_RESEND, userId.toString(),
                Map.of("tenantId", tenantId.toString(), "email", account.email()));
        return delivery;
    }

    /** 开通结果：账号与激活链接 */
    public record CreatedAccount(AdminAccountRepository.AdminAccount account, String activationUrl,
                                 boolean mailSent) {}
}
