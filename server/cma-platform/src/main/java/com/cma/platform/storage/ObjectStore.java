package com.cma.platform.storage;

import java.io.InputStream;
import java.util.UUID;

/**
 * 文件存储接口：私有化默认 MinIO，SaaS 可切换为所在云对象存储（S3 协议）。
 *
 * <p>对象路径固定为 {@code {tenantId}/{projectId}/{key}}（架构 5.4）。租户取自请求上下文，
 * 项目由调用方显式传入，因此越权访问在实现层统一拒绝：
 * 上传只接受项目内相对路径，下载与删除接受完整路径（通常来自数据库）但必须落在当前租户与指定项目之下。
 */
public interface ObjectStore {

    /**
     * 上传项目内对象。
     *
     * @param projectId 所属项目
     * @param key       项目内相对路径，如 {@code reports/2026-12-16/report.pdf}
     * @param size      字节数，未知时传 -1
     * @return 完整对象路径，供调用方落库
     */
    String put(UUID projectId, String key, InputStream in, long size, String contentType);

    /**
     * 下载对象。
     *
     * @param projectId 期望所属项目
     * @param path      完整对象路径
     * @throws com.cma.common.BizException 路径不属于当前租户与项目（40301）、格式非法（40001）、对象不存在（40401）
     */
    InputStream get(UUID projectId, String path);

    /**
     * 删除对象；对象不存在时静默忽略。
     *
     * @param projectId 期望所属项目
     * @param path      完整对象路径
     */
    void delete(UUID projectId, String path);
}
