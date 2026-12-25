package com.cma.project.domain;

import java.util.UUID;

/**
 * 项目归档时撤销无代理持续采样意图（A-04）。由 cma-discovery 的采样服务实现，在 cma-app 装配；
 * 同一事务内置 stopping/project_archived，提交后通知节点停采，节点离线时保留意图等待重发。
 */
public interface ProjectSamplingStopper {

    /** 返回被置为停止中的采样作业数 */
    int stopProjectSampling(UUID tenantId, UUID projectId);
}
