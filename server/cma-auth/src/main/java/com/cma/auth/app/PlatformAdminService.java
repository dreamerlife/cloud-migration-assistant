package com.cma.auth.app;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.auth.domain.Tenant;
import com.cma.auth.domain.TenantRepository;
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
 * 平台管理员用例：创建客户租户及首个租户管理员、查看客户租户列表、重发未激活租户管理员的激活链接。
 * 不管理租户内服务方账号，也不访问任何租户项目业务数据。
 */
@Service
public class PlatformAdminService {

    private final TenantRepository tenants;
    private final AdminAccountRepository accounts;
    private final AccountActivationService activations;
    private final AuditService audit;
    private final Clock clock;

    public PlatformAdminService(TenantRepository tenants, AdminAccountRepository accounts,
                                AccountActivationService activations, AuditService audit, Clock clock) {
        this.tenants = tenants;
        this.accounts = accounts;
        this.activations = activations;
        this.audit = audit;
        this.clock = clock;
    }

    public List<TenantRepository.TenantAdminView> listTenants() {
        return tenants.listCustomerTenants();
    }

    /** 事务内创建客户租户、首个租户管理员（待激活）与激活令牌；邮件失败不回滚 */
    @Transactional
    public CreatedTenant createTenant(UUID actorTenantId, UUID actor, String rawName, String rawAdminEmail,
                                      String rawAdminName) {
        String name = AdminInputs.requiredName(rawName, "name", 128);
        String adminName = AdminInputs.requiredName(rawAdminName, "adminName", 64);
        String adminEmail = AdminInputs.email(rawAdminEmail, "adminEmail");
        Instant now = clock.instant();
        UUID tenantId = Ids.uuidv7();
        UUID adminId = Ids.uuidv7();
        Tenant tenant = new Tenant(tenantId, name, Tenant.KIND_CUSTOMER, now);
        if (!tenants.insert(tenant)) {
            throw new BizException(ErrorCode.CONFLICT, "租户创建失败");
        }
        AdminAccountRepository.AdminAccount admin = new AdminAccountRepository.AdminAccount(
                adminId, tenantId, adminEmail, adminName, AdminLevel.TENANT_ADMIN, false, now, false);
        if (!accounts.insert(admin, null)) {
            throw new BizException(ErrorCode.CONFLICT, "该邮箱账号已存在");
        }
        AccountActivationService.Delivery delivery =
                activations.issueAndSend(tenantId, adminId, adminEmail, adminName, actor);
        audit.record(actorTenantId, actor, null, AuditActions.TENANT_CREATE, tenantId.toString(),
                Map.of("name", name));
        audit.record(actorTenantId, actor, null, AuditActions.ACCOUNT_CREATE, adminId.toString(),
                Map.of("tenantId", tenantId.toString(), "email", adminEmail,
                        "adminLevel", AdminLevel.TENANT_ADMIN.name()));
        return new CreatedTenant(tenant, admin, delivery.activationUrl(), delivery.mailSent());
    }

    /** 仅补设缺失的首位管理员。按租户串行化，不隐式接管同邮箱账号。 */
    @Transactional
    public AccountActivationService.Delivery assignAdmin(UUID actorTenantId, UUID actor, UUID tenantId,
                                                         String rawEmail, String rawName, boolean existing) {
        String email = AdminInputs.email(rawEmail, "email");
        if (!accounts.lockCustomerTenant(tenantId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "租户不存在");
        }
        if (accounts.hasTenantAdmin(tenantId)) {
            throw new BizException(ErrorCode.CONFLICT, "租户已有管理员");
        }
        UUID userId;
        AccountActivationService.Delivery delivery;
        if (existing) {
            userId = accounts.findByEmail(tenantId, email)
                    .filter(account -> account.adminLevel() == null && account.activated() && !account.customerAccount())
                    .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, "请选择本租户已激活的服务方账号")).id();
            if (!accounts.grantTenantAdmin(tenantId, userId)) {
                throw new BizException(ErrorCode.CONFLICT, "账号状态已变化，请刷新");
            }
            delivery = new AccountActivationService.Delivery(null, false);
        } else {
            String name = AdminInputs.requiredName(rawName, "name", 64);
            userId = Ids.uuidv7();
            var admin = new AdminAccountRepository.AdminAccount(userId, tenantId, email, name,
                    AdminLevel.TENANT_ADMIN, false, clock.instant(), false);
            if (!accounts.insert(admin, null)) {
                throw new BizException(ErrorCode.CONFLICT, "该邮箱账号已存在");
            }
            delivery = activations.issueAndSend(tenantId, userId, email, name, actor);
            audit.record(actorTenantId, actor, null, AuditActions.ACCOUNT_CREATE, userId.toString(),
                    Map.of("tenantId", tenantId.toString(), "email", email, "adminLevel", AdminLevel.TENANT_ADMIN.name()));
        }
        audit.record(actorTenantId, actor, null, AuditActions.TENANT_ADMIN_ASSIGN, userId.toString(),
                Map.of("tenantId", tenantId.toString(), "email", email, "existing", existing));
        return delivery;
    }

    /** 重发租户管理员激活链接：撤销旧令牌，仅未激活的客户租户管理员可重发 */
    @Transactional
    public AccountActivationService.Delivery resendTenantAdminActivation(UUID actorTenantId, UUID actor,
                                                                          UUID tenantId, UUID userId) {
        tenants.findById(tenantId).filter(Tenant::isCustomer)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "租户不存在"));
        AdminAccountRepository.AdminAccount admin = accounts.findById(userId, tenantId)
                .filter(candidate -> candidate.adminLevel() == AdminLevel.TENANT_ADMIN)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账号不存在"));
        if (admin.activated()) {
            throw new BizException(ErrorCode.CONFLICT, "账号已激活，无需重发激活链接");
        }
        AccountActivationService.Delivery delivery =
                activations.issueAndSend(tenantId, userId, admin.email(), admin.name(), actor);
        audit.record(actorTenantId, actor, null, AuditActions.ACTIVATION_RESEND, userId.toString(),
                Map.of("tenantId", tenantId.toString(), "email", admin.email()));
        return delivery;
    }

    /** 创建结果：租户、首个租户管理员与激活链接 */
    public record CreatedTenant(Tenant tenant, AdminAccountRepository.AdminAccount admin,
                                String activationUrl, boolean mailSent) {}
}
