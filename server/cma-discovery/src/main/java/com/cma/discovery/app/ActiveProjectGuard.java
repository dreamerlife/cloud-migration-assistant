package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 采集任务与节点上报的项目可写校验（T2-07）：归档项目拒绝写入（40302），项目不存在返回 40401。
 * HTTP 写请求另由 cma-auth 的 ArchivedProjectInterceptor 拦截；节点上报路径没有请求拦截器，
 * 必须在此显式校验，避免归档后仍在运行的节点继续写入。
 */
@Component
public class ActiveProjectGuard {

    private final ProjectStatusResolver statusResolver;

    public ActiveProjectGuard(ProjectStatusResolver statusResolver) {
        this.statusResolver = statusResolver;
    }

    public void requireWritable(UUID projectId) {
        ProjectStatus status = statusResolver.resolve(projectId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "项目不存在"));
        if (status == ProjectStatus.ARCHIVED) {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED);
        }
    }

    /** 项目存在且未归档时返回 true（用于无异常契约的端口，如 Agent 换证令牌校验） */
    public boolean isWritable(UUID projectId) {
        return statusResolver.resolve(projectId)
                .map(status -> status != ProjectStatus.ARCHIVED)
                .orElse(false);
    }
}
