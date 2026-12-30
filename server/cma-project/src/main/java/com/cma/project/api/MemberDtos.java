package com.cma.project.api;

import com.cma.common.Role;
import com.cma.project.domain.ProjectMember;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** 成员请求与响应（T1-05，需求 PJ-03） */
public final class MemberDtos {

    private MemberDtos() {}

    /** 邀请成员：邮箱在租户内已有账号时直接加入，否则新建客户账号并发送邀请邮件 */
    public record InviteRequest(
            @NotBlank(message = "不能为空") @Email(message = "格式不正确") String email,
            @Size(min = 1, max = 3, message = "请选择一至三个角色") @NotNull(message = "不能为空") List<@NotNull Role> roles) {}

    public record UpdateRolesRequest(
            @Size(min = 1, max = 3, message = "请选择一至三个角色") @NotNull(message = "不能为空") List<@NotNull Role> roles) {}

    public record MemberResponse(UUID userId, String email, String name, List<Role> roles, boolean activated,
                                 boolean serviceEligible) {

        public static MemberResponse from(ProjectMember member) {
            return new MemberResponse(member.userId(), member.email(), member.name(), member.roles(),
                    member.activated(), member.serviceEligible());
        }
    }

    /**
     * 邀请结果。
     *
     * @param inviteUrl 新建客户账号时的设置密码链接；账号邀请为空
     * @param mailSent  邮件是否发送成功；为 false 时请把邀请链接手工转发
     */
    public record InviteResponse(MemberResponse member, String inviteUrl, boolean mailSent) {}
}
