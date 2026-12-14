package com.cma.common;

/** 统一返回结构 {code, message, data}（docs/api/README.md） */
public record ApiResponse<T>(int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) { return new ApiResponse<>(ErrorCode.OK.code(), "ok", data); }

    public static <T> ApiResponse<T> fail(ErrorCode code) { return new ApiResponse<>(code.code(), code.message(), null); }

    public static <T> ApiResponse<T> fail(ErrorCode code, String message, T data) {
        return new ApiResponse<>(code.code(), message == null ? code.message() : message, data);
    }
}
