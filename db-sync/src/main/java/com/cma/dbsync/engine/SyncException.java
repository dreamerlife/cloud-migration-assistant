package com.cma.dbsync.engine;

/** Persistent failure while applying changes to the target database. */
public class SyncException extends RuntimeException {

    public SyncException(String message) {
        super(message);
    }

    public SyncException(String message, Throwable cause) {
        super(message, cause);
    }
}
