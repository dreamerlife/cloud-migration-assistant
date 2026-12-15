package com.cma.dbsync.util;

import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.SyncSpecParser;

import java.nio.file.Path;

public final class TestSpecs {

    private TestSpecs() {
    }

    public static SyncSpec mysql(Path dir) {
        return SyncSpecParser.parseJson("""
                {
                  "source": {
                    "type": "mysql",
                    "jdbcUrl": "jdbc:mysql://127.0.0.1:3306/srcdb",
                    "user": "root",
                    "password": "pw",
                    "database": "srcdb"
                  },
                  "target": {
                    "type": "mysql",
                    "jdbcUrl": "jdbc:mysql://127.0.0.1:3307/tgtdb",
                    "user": "root",
                    "password": "pw",
                    "database": "tgtdb"
                  },
                  "tables": [
                    {"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}
                  ],
                  "offsetFile": "%s",
                  "statusPort": 18081,
                  "batchSize": 500,
                  "commitIntervalMs": 200,
                  "targetPoolSize": 8
                }
                """.formatted(dir.resolve("offsets.dat")));
    }

    public static SyncSpec postgres(Path dir) {
        return SyncSpecParser.parseJson("""
                {
                  "source": {
                    "type": "postgresql",
                    "jdbcUrl": "jdbc:postgresql://127.0.0.1:5432/srcdb",
                    "user": "postgres",
                    "password": "pw",
                    "database": "srcdb"
                  },
                  "target": {
                    "type": "postgresql",
                    "jdbcUrl": "jdbc:postgresql://127.0.0.1:5433/tgtdb",
                    "user": "postgres",
                    "password": "pw",
                    "database": "tgtdb"
                  },
                  "tables": [
                    {"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}
                  ],
                  "offsetFile": "%s",
                  "statusPort": 18082,
                  "slotName": "cma_test",
                  "publicationName": "cma_test_pub",
                  "topicPrefix": "cma_test"
                }
                """.formatted(dir.resolve("pg-offsets.dat")));
    }
}
