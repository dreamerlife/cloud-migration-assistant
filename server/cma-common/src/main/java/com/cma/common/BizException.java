package com.cma.common;

public class BizException extends RuntimeException {

    private final int code;

    public BizException(int code, String message) { super(message); this.code = code; }

    public int code() { return code; }
}
