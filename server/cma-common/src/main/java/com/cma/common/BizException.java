package com.cma.common;

/** 业务异常：由全局异常处理转换为 {code, message, data} 与对应 HTTP 状态 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;
    private final transient Object data;

    public BizException(ErrorCode errorCode) { this(errorCode, errorCode.message(), null); }

    public BizException(ErrorCode errorCode, String message) { this(errorCode, message, null); }

    public BizException(ErrorCode errorCode, String message, Object data) {
        super(message == null ? errorCode.message() : message);
        this.errorCode = errorCode;
        this.data = data;
    }

    public ErrorCode errorCode() { return errorCode; }

    public int code() { return errorCode.code(); }

    public Object data() { return data; }
}
