package com.cma.project.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.project.app.MemberService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 项目成员接口（T1-05，需求 PJ-03）：成员列表、邀请、修改角色、移除。
 * 全部按 PRD 2.1「管理项目与成员」校验权限码 MEMBER；归档项目的写操作由归档守卫返回 40302。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/members")
@RequirePerm(Permission.MEMBER)
public class MemberController {

    private final MemberService memberService;

    public MemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    @GetMapping
    public ApiResponse<List<MemberDtos.MemberResponse>> list(@PathVariable UUID projectId) {
        List<MemberDtos.MemberResponse> items = memberService.list(projectId).stream()
                .map(MemberDtos.MemberResponse::from)
                .toList();
        return ApiResponse.ok(items);
    }

    @PostMapping
    public ApiResponse<MemberDtos.InviteResponse> invite(@PathVariable UUID projectId,
                                                         @AuthenticationPrincipal TenantAware principal,
                                                         @Valid @RequestBody MemberDtos.InviteRequest request) {
        MemberService.InviteResult result = memberService.invite(projectId, request.email(), request.roles(),
                principal);
        return ApiResponse.ok(new MemberDtos.InviteResponse(
                MemberDtos.MemberResponse.from(result.member()), result.inviteUrl(), result.mailSent()));
    }

    @PutMapping("/{userId}")
    public ApiResponse<MemberDtos.MemberResponse> updateRoles(@PathVariable UUID projectId,
                                                             @PathVariable UUID userId,
                                                             @Valid @RequestBody MemberDtos.UpdateRolesRequest request) {
        return ApiResponse.ok(MemberDtos.MemberResponse.from(
                memberService.changeRoles(projectId, userId, request.roles())));
    }

    @DeleteMapping("/{userId}")
    public ApiResponse<Void> remove(@PathVariable UUID projectId, @PathVariable UUID userId) {
        memberService.remove(projectId, userId);
        return ApiResponse.ok(null);
    }
}
