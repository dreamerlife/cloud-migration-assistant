package com.cma.dbsync.core;

/** Thrown when a DDL/TRUNCATE event is observed while policy is FAIL. */
public class DdlEventException extends RuntimeException {

    public DdlEventException(String message) {
        super(message);
    }
}
