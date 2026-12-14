package com.cma.common;

/** 40001 参数校验失败时 data 中的单项错误 */
public record FieldViolation(String field, String message) {}
