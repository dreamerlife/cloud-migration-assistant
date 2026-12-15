package com.cma.dbsync.engine;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/** Creates the target JDBC connection pool with UTC session/timezone handling. */
public final class HikariPoolFactory {

    private HikariPoolFactory() {
    }

    public static HikariDataSource createTargetPool(SyncSpec spec) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(spec.targetJdbcUrl());
        cfg.setUsername(spec.targetUser());
        cfg.setPassword(spec.targetPassword() == null ? "" : spec.targetPassword());
        cfg.setMaximumPoolSize(spec.targetPoolSize());
        cfg.setMinimumIdle(Math.min(1, spec.targetPoolSize()));
        cfg.setPoolName("cma-dbsync-target");
        cfg.setConnectionTimeout(10_000L);
        cfg.setValidationTimeout(5_000L);
        cfg.setInitializationFailTimeout(10_000L);
        cfg.setAutoCommit(true);
        if (spec.targetType() == DatabaseType.MYSQL) {
            cfg.setDriverClassName("com.mysql.cj.jdbc.Driver");
            cfg.addDataSourceProperty("connectionTimeZone", "UTC");
            cfg.addDataSourceProperty("forceConnectionTimeZoneToSession", "true");
            cfg.setConnectionInitSql("SET time_zone = '+00:00'");
        } else {
            cfg.setDriverClassName("org.postgresql.Driver");
            cfg.setConnectionInitSql("SET TIME ZONE 'UTC'");
        }
        return new HikariDataSource(cfg);
    }
}
