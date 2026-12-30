package com.cma.it;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.ProjectRoleContext;
import com.cma.common.RequirePerm;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅存在于测试类路径：每个权限码一个接口，用于生成"4 角色 × 全部权限码"的权限测试。
 * 走正式安全过滤链与权限拦截器；返回当前角色，便于断言上下文写入。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/_perm")
class ItPermissionController {

    @GetMapping("/task")
    @RequirePerm(Permission.TASK)
    ApiResponse<String> task(@PathVariable String projectId) { return current(); }

    @GetMapping("/migration")
    @RequirePerm(Permission.MIGRATION)
    ApiResponse<String> migration(@PathVariable String projectId) { return current(); }

    @GetMapping("/view")
    @RequirePerm(Permission.VIEW)
    ApiResponse<String> view(@PathVariable String projectId) { return current(); }

    @GetMapping("/adjust")
    @RequirePerm(Permission.ADJUST)
    ApiResponse<String> adjust(@PathVariable String projectId) { return current(); }

    @GetMapping("/freeze")
    @RequirePerm(Permission.FREEZE)
    ApiResponse<String> freeze(@PathVariable String projectId) { return current(); }

    @GetMapping("/survey")
    @RequirePerm(Permission.SURVEY)
    ApiResponse<String> survey(@PathVariable String projectId) { return current(); }

    @GetMapping("/member")
    @RequirePerm(Permission.MEMBER)
    ApiResponse<String> member(@PathVariable String projectId) { return current(); }

    @GetMapping("/workbench")
    @RequirePerm(Permission.WORKBENCH)
    ApiResponse<String> workbench(@PathVariable String projectId) { return current(); }

    private static ApiResponse<String> current() {
        return ApiResponse.ok(String.join(",", ProjectRoleContext.roles().stream().map(Enum::name).toList()));
    }
}
