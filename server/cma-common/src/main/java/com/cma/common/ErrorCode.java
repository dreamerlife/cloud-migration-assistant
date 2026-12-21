package com.cma.common;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 错误码（docs/api/errors.md）。新增或修改错误码时同步更新该文档，ErrorCodeDocTest 校验两者一致。
 * HTTP 状态用 int 表示，cma-common 不依赖 spring-web。
 */
public enum ErrorCode {
    OK(0, 200, "成功"),
    BAD_REQUEST(40001, 400, "参数校验失败"),
    TOO_MANY_TARGETS(40002, 400, "单个采集任务地址超过 500 个"),
    INVALID_INVENTORY(40003, 400, "资产清单超过 2000 行或格式错误"),
    UNAUTHORIZED(40101, 401, "未登录或登录已过期"),
    ACCOUNT_LOCKED(40102, 401, "账号已锁定，请 15 分钟后重试"),
    FORBIDDEN(40301, 403, "当前角色无此权限"),
    PROJECT_ARCHIVED(40302, 403, "项目已归档，数据只读"),
    CUSTOMER_FROZEN_ONLY(40303, 403, "仅能查看已定版结果"),
    NOT_FOUND(40401, 404, "资源不存在"),
    METHOD_NOT_ALLOWED(40501, 405, "请求方法不支持"),
    CONFLICT(40901, 409, "状态冲突"),
    ASSESSMENT_NOT_FROZEN(40902, 409, "评估未定版，不能生成报告"),
    PAYLOAD_TOO_LARGE(41301, 413, "上传文件超过大小限制"),
    UNSUPPORTED_MEDIA_TYPE(41501, 415, "不支持的请求格式"),
    PRECHECK_FAILED(42201, 422, "迁移前置检查未通过"),
    TARGET_NOT_WRITABLE(42202, 422, "目标无写入权限"),
    DB_TYPE_NOT_SUPPORTED(42203, 422, "该数据库类型一期不支持迁移"),
    INTERNAL_ERROR(50001, 500, "服务内部错误"),
    NODE_OFFLINE(50301, 503, "节点离线"),
    MODEL_UNAVAILABLE(50302, 503, "模型不可用，已切换规则问答"),
    CREDENTIAL_SYNC_FAILED(50303, 503, "凭据同步到节点失败"),
    NODE_DIST_UNAVAILABLE(50304, 503, "节点安装包不可用"),
    AGENT_DIST_UNAVAILABLE(50305, 503, "Agent 安装包不可用");

    private static final Map<Integer, ErrorCode> BY_CODE =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(ErrorCode::code, Function.identity()));

    private final int code;
    private final int httpStatus;
    private final String message;

    ErrorCode(int code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int code() { return code; }

    public int httpStatus() { return httpStatus; }

    /** 默认提示，可直接展示给用户 */
    public String message() { return message; }

    /** 未登记的码返回 INTERNAL_ERROR */
    public static ErrorCode of(int code) { return BY_CODE.getOrDefault(code, INTERNAL_ERROR); }
}
