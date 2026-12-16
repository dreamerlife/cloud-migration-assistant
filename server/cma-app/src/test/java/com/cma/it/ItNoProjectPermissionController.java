package com.cma.it;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅存在于测试类路径：路径中不带 projectId 的权限接口，
 * 用于验证从查询参数或请求头解析项目上下文。
 */
@RestController
@RequestMapping("/api/v1/_perm-noctx")
class ItNoProjectPermissionController {

    @GetMapping("/task")
    @RequirePerm(Permission.TASK)
    ApiResponse<String> task() { return ApiResponse.ok("ok"); }
}
