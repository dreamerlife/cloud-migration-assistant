package com.cma.dbsync.it;

import com.cma.dbsync.spec.DatabaseType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Path;

@Testcontainers
class PostgresIncrementalSyncTest {

    @Container
    static final PostgreSQLContainer<?> SOURCE = new PostgreSQLContainer<>("postgres:14")
            .withDatabaseName("srcdb")
            .withUsername("sync")
            .withPassword("syncpw")
            .withCommand("postgres", "-c", "wal_level=logical", "-c", "max_replication_slots=10",
                    "-c", "max_wal_senders=10", "-c", "max_connections=100");

    @Container
    static final PostgreSQLContainer<?> TARGET = new PostgreSQLContainer<>("postgres:14")
            .withDatabaseName("tgtdb")
            .withUsername("sync")
            .withPassword("syncpw")
            .withCommand("postgres", "-c", "wal_level=logical", "-c", "max_replication_slots=10",
                    "-c", "max_wal_senders=10", "-c", "max_connections=100");

    @Test
    void fullChainIncrementalSyncWithRestart(@TempDir Path dir) throws Exception {
        IntegrationHarness.runScenario(DatabaseType.POSTGRESQL,
                new IntegrationHarness.Endpoint(SOURCE.getJdbcUrl(), SOURCE.getUsername(), SOURCE.getPassword(), SOURCE.getDatabaseName()),
                new IntegrationHarness.Endpoint(TARGET.getJdbcUrl(), TARGET.getUsername(), TARGET.getPassword(), TARGET.getDatabaseName()),
                dir);
    }
}
