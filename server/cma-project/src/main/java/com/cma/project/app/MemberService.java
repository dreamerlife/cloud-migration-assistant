package com.cma.project.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.Invitation;
import com.cma.common.InvitationRepository;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.common.TokenDigests;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.cma.platform.mail.MailProperties;
import com.cma.platform.mail.MailSender;
import com.cma.project.domain.InvitedAccountRepository;
import com.cma.project.domain.MemberRules;
import com.cma.project.domain.ProjectMember;
import com.cma.project.domain.ProjectMemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 成员用例（T1-05，需求 PJ-03）：
 * 成员列表、按账号邀请、按邮箱邀请客户（首次登录设置密码）、修改角色、移除成员。
 * 邮件发送失败不影响成员创建：邀请链接随接口返回，由项目经理手工转发。
 */
@Service
public class MemberService {

    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    /** 邀请令牌有效期 */
    private static final Duration INVITATION_TTL = Duration.ofDays(7);
    private static final String INVITATION_SUBJECT = "云迁移助手：项目邀请";

    private final ProjectMemberRepository members;
    private final InvitedAccountRepository accounts;
    private final InvitationRepository invitations;
    private final ProjectRoleResolver roleResolver;
    private final MailSender mailSender;
    private final MailProperties mailProperties;
    private final AuditService auditService;
    private final Clock clock;

    public MemberService(ProjectMemberRepository members, InvitedAccountRepository accounts,
                         InvitationRepository invitations, ProjectRoleResolver roleResolver,
                         MailSender mailSender, MailProperties mailProperties, AuditService auditService,
                         Clock clock) {
        this.members = members;
        this.accounts = accounts;
        this.invitations = invitations;
        this.roleResolver = roleResolver;
        this.mailSender = mailSender;
        this.mailProperties = mailProperties;
        this.auditService = auditService;
        this.clock = clock;
    }

    public List<ProjectMember> list(UUID projectId) {
        return members.findByProject(projectId);
    }

    /**
     * 邀请成员：邮箱在租户内已有账号时直接加入项目（账号邀请）；
     * 没有账号时新建客户账号并发送邀请邮件，首次登录时设置密码（仅限客户角色）。
     */
    @Transactional
    public InviteResult invite(UUID projectId, String email, List<Role> requested, TenantAware inviter) {
        List<Role> roles = Role.normalize(requested);
        String normalized = normalize(email);
        UUID tenantId = inviter.tenantId();
        var existing = accounts.findByEmail(tenantId, normalized);
        UUID userId;
        boolean newAccount = existing.isEmpty();
        if (newAccount) {
            if (!roles.contains(Role.CUSTOMER)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "服务方成员需由管理员先开通账号后再邀请");
            }
            userId = accounts.create(tenantId, normalized, normalized.substring(0, normalized.indexOf('@')));
        } else {
            userId = existing.get().id();
        }
        if (!roleResolver.resolve(projectId, userId).isEmpty()) {
            throw new BizException(ErrorCode.CONFLICT, "该用户已是项目成员");
        }
        if (!roles.contains(Role.CUSTOMER) && !members.canServe(tenantId, userId)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "服务方角色仅可分配给已激活的服务方账号");
        }
        members.add(projectId, tenantId, userId, roles);
        auditService.record(projectId, AuditActions.MEMBER_INVITE, normalized,
                Map.of("roles", roles, "newAccount", newAccount));
        if (!newAccount) {
            return new InviteResult(memberOf(projectId, userId), null, sendMail(normalized,
                    "您已被加入云迁移助手项目，请登录查看。"));
        }
        Instant now = clock.instant();
        String token = TokenDigests.randomToken();
        invitations.insert(new Invitation(Ids.uuidv7(), tenantId, projectId, userId, normalized, Role.CUSTOMER,
                now.plus(INVITATION_TTL), null), TokenDigests.sha256Hex(token));
        String url = mailProperties.invitationUrl(token);
        boolean mailSent = (url.startsWith("https://") || url.startsWith("http://")) && sendMail(normalized, """
                您已被邀请加入云迁移助手项目，租户标识为 %s，请打开以下链接设置密码后登录（7 天内有效）：
                %s
                """.formatted(tenantId, url));
        return new InviteResult(memberOf(projectId, userId), url, mailSent);
    }

    /** 修改角色；项目至少保留一名项目经理 */
    @Transactional
    public ProjectMember changeRoles(UUID projectId, UUID userId, List<Role> requested) {
        List<Role> roles = Role.normalize(requested);
        members.lockProject(projectId);
        List<Role> current = requireMember(projectId, userId);
        MemberRules.requireProjectManagerRemains(current, roles, members.countByRole(projectId, Role.PM));
        if (!roles.contains(Role.CUSTOMER) && !memberOf(projectId, userId).serviceEligible()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "服务方角色仅可分配给已激活的服务方账号");
        }
        members.updateRoles(projectId, userId, roles);
        auditService.record(projectId, AuditActions.MEMBER_ROLE_CHANGE, userId.toString(),
                Map.of("from", current, "to", roles));
        return memberOf(projectId, userId);
    }

    /** 移除成员；项目至少保留一名项目经理 */
    @Transactional
    public void remove(UUID projectId, UUID userId) {
        members.lockProject(projectId);
        List<Role> current = requireMember(projectId, userId);
        MemberRules.requireProjectManagerRemains(current, List.of(), members.countByRole(projectId, Role.PM));
        members.remove(projectId, userId);
        auditService.record(projectId, AuditActions.MEMBER_REMOVE, userId.toString(),
                Map.of("roles", current));
    }

    private List<Role> requireMember(UUID projectId, UUID userId) {
        List<Role> roles = roleResolver.resolve(projectId, userId);
        if (roles.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "该用户不是项目成员");
        }
        return roles;
    }

    private ProjectMember memberOf(UUID projectId, UUID userId) {
        return members.findByProject(projectId).stream()
                .filter(member -> member.userId().equals(userId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "该用户不是项目成员"));
    }

    private boolean sendMail(String to, String body) {
        try {
            return mailSender.send(to, INVITATION_SUBJECT, body);
        } catch (RuntimeException e) {
            log.warn("邀请邮件发送失败，请把邀请链接手工转发");
            return false;
        }
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "邮箱格式不正确");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 邀请结果。
     *
     * @param inviteUrl 新建客户账号时的设置密码链接；账号邀请为空
     * @param mailSent  邮件是否发送成功
     */
    public record InviteResult(ProjectMember member, String inviteUrl, boolean mailSent) {}
}
