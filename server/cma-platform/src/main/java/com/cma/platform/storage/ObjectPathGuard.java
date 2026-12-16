package com.cma.platform.storage;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;

import java.util.UUID;

/**
 * 对象存储路径前缀校验（T1-02，架构 5.4 文件存储）：对象路径必须位于 {tenant}/{project}/ 之下。
 * T1-07 的 MinIO 实现通过本类在读写前校验前缀，跨租户或跨项目访问一律拒绝。
 */
public final class ObjectPathGuard {

    private ObjectPathGuard() {}

    /** 租户与项目的路径前缀，末尾带分隔符 */
    public static String prefix(UUID tenantId, UUID projectId) {
        return requireId(tenantId, "tenantId") + "/" + requireId(projectId, "projectId") + "/";
    }

    /**
     * 校验对象路径属于指定租户与项目，返回规范化后的路径。
     *
     * @throws BizException 路径越界（40301）或格式非法（40001）
     */
    public static String requireWithin(UUID tenantId, UUID projectId, String objectKey) {
        String prefix = prefix(tenantId, projectId);
        String normalized = normalize(objectKey);
        if (!normalized.startsWith(prefix)) {
            throw new BizException(ErrorCode.FORBIDDEN, "对象路径不属于当前租户与项目");
        }
        return normalized;
    }

    /** 去掉开头的分隔符，拒绝空路径与包含上级目录的路径 */
    static String normalize(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "对象路径不能为空");
        }
        String normalized = objectKey.startsWith("/") ? objectKey.substring(1) : objectKey;
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "对象路径不能包含上级目录");
            }
        }
        return normalized;
    }

    private static String requireId(UUID id, String name) {
        if (id == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, name + " 不能为空");
        }
        return id.toString();
    }
}
