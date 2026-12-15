package com.cma.dbsync.it;

import com.cma.dbsync.spec.DatabaseType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers
class MysqlIncrementalSyncTest {

    @Container
    static final MySQLContainer<?> SOURCE = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("srcdb")
            .withUsername("sync")
            .withPassword("syncpw")
            .withCommand("--server-id=1", "--log-bin=mysql-bin", "--binlog-format=ROW",
                    "--binlog-row-image=FULL", "--binlog-expire-logs-seconds=259200", "--local-infile=1");

    @Container
    static final MySQLContainer<?> TARGET = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("tgtdb")
            .withUsername("sync")
            .withPassword("syncpw")
            .withCommand("--local-infile=1");

    @Test
    void fullChainIncrementalSyncWithRestart(@TempDir Path dir) throws Exception {
        var grant = SOURCE.execInContainer("mysql", "-uroot", "-p" + SOURCE.getPassword(), "-e",
                "GRANT SELECT, RELOAD, SHOW DATABASES, SHOW VIEW, REPLICATION SLAVE, REPLICATION CLIENT ON *.* "
                        + "TO 'sync'@'%'; GRANT ALL PRIVILEGES ON srcdb.* TO 'sync'@'%'; FLUSH PRIVILEGES;");
        assertEquals(0, grant.getExitCode(), "grant failed: " + grant.getStdout() + grant.getStderr());
        IntegrationHarness.runScenario(DatabaseType.MYSQL,
                new IntegrationHarness.Endpoint(SOURCE.getJdbcUrl(), SOURCE.getUsername(), SOURCE.getPassword(), SOURCE.getDatabaseName()),
                new IntegrationHarness.Endpoint(TARGET.getJdbcUrl(), TARGET.getUsername(), TARGET.getPassword(), TARGET.getDatabaseName()),
                dir);
    }
}
