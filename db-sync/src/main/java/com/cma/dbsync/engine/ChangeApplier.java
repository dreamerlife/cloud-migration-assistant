package com.cma.dbsync.engine;

import com.cma.dbsync.core.ChangeRecord;

import java.util.List;

/** Applies a batch of normalized DML changes to the target database. */
@FunctionalInterface
public interface ChangeApplier {
    void apply(List<ChangeRecord> changes);
}
