package com.cma.discovery.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T2-09 中间件与数据库识别：10 类样例、版本来源、端口不符、版本缺失、多实例、大小写/路径与主机角色推断 */
class MiddlewareDetectorTest {

    private static HostInventory.ProcessInfo proc(int pid, String comm, String args) {
        return new HostInventory.ProcessInfo(pid, comm, args);
    }

    private static HostInventory.PortInfo port(int port, int pid, String process) {
        return new HostInventory.PortInfo("tcp", "0.0.0.0", port, process, pid);
    }

    private static HostInventory.PackageInfo pkg(String name, String version) {
        return new HostInventory.PackageInfo(name, version, "rpm");
    }

    private static HostInventory inventory(List<HostInventory.ProcessInfo> processes,
                                           List<HostInventory.PortInfo> ports,
                                           List<HostInventory.PackageInfo> packages) {
        return new HostInventory(processes, ports, packages, List.of(), List.of(), List.of(), List.of());
    }

    private static MiddlewareDetection only(MiddlewareDetector.Result result, MiddlewareType type) {
        List<MiddlewareDetection> matched = result.middleware().stream()
                .filter(detection -> detection.type() == type)
                .toList();
        assertEquals(1, matched.size(), "应识别到 1 个 " + type.code());
        return matched.get(0);
    }

    @Test
    void detectsNginxFromProcessAndPackageVersion() {
        HostInventory inv = inventory(
                List.of(proc(101, "NGINX", "nginx: master process /usr/sbin/nginx")),
                List.of(port(80, 101, "nginx")),
                List.of(pkg("NGINX", "1.20.1-10.el8")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.NGINX);
        assertEquals("1.20.1-10.el8", detection.version());
        assertEquals("pid:101", detection.instanceKey());
        assertEquals("NGINX", detection.evidence().processName());
        assertEquals(101, detection.evidence().pid());
        assertEquals(List.of(80), detection.evidence().ports());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals("NGINX", detection.evidence().versionPackage());
        assertEquals(List.of(HostRole.WEB), result.roles());
    }

    @Test
    void detectsApacheFromPathProcessNameAndPackageVersion() {
        HostInventory inv = inventory(
                List.of(proc(102, "/usr/sbin/HTTPD", "/usr/sbin/httpd -DFOREGROUND")),
                List.of(),
                List.of(pkg("apache2", "2.4.52-1ubuntu4")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.APACHE);
        assertEquals("2.4.52-1ubuntu4", detection.version());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals("apache2", detection.evidence().versionPackage());
        assertEquals(List.of(HostRole.WEB), result.roles());
    }

    @Test
    void detectsTomcatFromJavaCatalinaArgsAndVersion() {
        HostInventory inv = inventory(
                List.of(proc(202, "java", "/usr/bin/java -Dcatalina.base=/opt/tomcat"
                        + " -Dcatalina.version=9.0.30 -jar /opt/tomcat/bin/bootstrap.jar")),
                List.of(port(8080, 202, "java")),
                List.of());

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.TOMCAT);
        assertEquals("9.0.30", detection.version());
        assertEquals("process_args", detection.evidence().versionSource());
        assertEquals("/opt/tomcat", detection.evidence().path());
        assertEquals(List.of(8080), detection.evidence().ports());
        assertEquals(List.of(HostRole.WEB), result.roles());
    }

    @Test
    void detectsIisFromWindowsProcessAndRegistryPackage() {
        HostInventory inv = new HostInventory(
                List.of(proc(2000, "W3WP.EXE", "C:\\Windows\\System32\\inetsrv\\w3wp.exe -ap DefaultAppPool")),
                List.of(port(80, 2000, "w3wp.exe")),
                List.of(new HostInventory.PackageInfo("Internet Information Services", "10.0.17763.1",
                        "registry")),
                List.of(new HostInventory.ServiceInfo("W3SVC", "World Wide Web Publishing Service")),
                List.of(), List.of(), List.of());

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.IIS);
        assertEquals("10.0.17763.1", detection.version());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals("Internet Information Services", detection.evidence().versionPackage());
        assertEquals(List.of(80), detection.evidence().ports());
        assertEquals(List.of(HostRole.WEB), result.roles());
    }

    @Test
    void detectsMysqlRequiringProcessAndPort() {
        HostInventory inv = inventory(
                List.of(proc(300, "mysqld", "/usr/sbin/mysqld")),
                List.of(port(3306, 300, "mysqld")),
                List.of(pkg("mysql-server", "8.0.36-0ubuntu0.22.04")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.MYSQL);
        assertEquals("8.0.36-0ubuntu0.22.04", detection.version());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals(List.of(3306), detection.evidence().ports());
        assertEquals(List.of(HostRole.DATABASE), result.roles());
    }

    @Test
    void detectsPostgresqlRequiringProcessAndPort() {
        HostInventory inv = inventory(
                List.of(proc(301, "postgres", "/usr/lib/postgresql/14/bin/postgres -D /var/lib/pgsql")),
                List.of(port(5432, 301, "postgres")),
                List.of(pkg("postgresql-14", "14.9-1.pgdg22.04+1")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.POSTGRESQL);
        assertEquals("14.9-1.pgdg22.04+1", detection.version());
        assertEquals("postgresql-14", detection.evidence().versionPackage());
        assertEquals(List.of(HostRole.DATABASE), result.roles());
    }

    @Test
    void detectsRedisRequiringProcessAndPort() {
        HostInventory inv = inventory(
                List.of(proc(302, "redis-server", "/usr/bin/redis-server 0.0.0.0:6379")),
                List.of(port(6379, 302, "redis-server")),
                List.of(pkg("redis-server", "6.2.7")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.REDIS);
        assertEquals("6.2.7", detection.version());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals(List.of(HostRole.CACHE), result.roles());
    }

    @Test
    void detectsOracleFromPmonProcessPortAndInstallPathVersion() {
        String args = "/u01/app/oracle/product/19.3.0/dbhome_1/bin/ora_pmon_orcl";
        HostInventory inv = inventory(
                List.of(proc(303, "ora_pmon_orcl", args)),
                List.of(port(1521, 303, "ora_pmon_orcl")),
                List.of());

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.ORACLE);
        assertEquals("19.3.0", detection.version());
        assertEquals("process_args_path", detection.evidence().versionSource());
        assertEquals(args, detection.evidence().path());
        assertEquals(List.of(HostRole.DATABASE), result.roles());
    }

    @Test
    void detectsSqlServerFromWindowsProcessPortAndRegistryPackage() {
        HostInventory inv = new HostInventory(
                List.of(proc(304, "sqlservr.exe",
                        "C:\\Program Files\\Microsoft SQL Server\\MSSQL15.MSSQLSERVER\\MSSQL\\Binn\\sqlservr.exe")),
                List.of(port(1433, 304, "sqlservr.exe")),
                List.of(new HostInventory.PackageInfo("Microsoft SQL Server 2019", "15.0.2000.5", "registry")),
                List.of(),
                List.of(), List.of(), List.of());

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.SQL_SERVER);
        assertEquals("15.0.2000.5", detection.version());
        assertEquals("package", detection.evidence().versionSource());
        assertEquals("Microsoft SQL Server 2019", detection.evidence().versionPackage());
        assertEquals(List.of(HostRole.DATABASE), result.roles());
    }

    @Test
    void detectsMongodbRequiringProcessAndPort() {
        HostInventory inv = inventory(
                List.of(proc(305, "mongod", "/usr/bin/mongod --config /etc/mongod.conf")),
                List.of(port(27017, 305, "mongod")),
                List.of(pkg("mongodb-org-server", "7.0.5")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        MiddlewareDetection detection = only(result, MiddlewareType.MONGODB);
        assertEquals("7.0.5", detection.version());
        assertEquals("mongodb-org-server", detection.evidence().versionPackage());
        assertEquals(List.of(HostRole.DATABASE), result.roles());
    }

    @Test
    void ignoresDatabaseWhenPortMismatchOrProcessMissing() {
        HostInventory wrongPort = inventory(
                List.of(proc(300, "mysqld", "/usr/sbin/mysqld")),
                List.of(port(3307, 300, "mysqld")),
                List.of(pkg("mysql-server", "8.0.36")));
        MiddlewareDetector.Result wrongPortResult = MiddlewareDetector.detect(wrongPort);
        assertTrue(wrongPortResult.middleware().isEmpty(), "端口不符不应识别为 MySQL");
        assertEquals(List.of(HostRole.APP), wrongPortResult.roles(), "有运行时数据但无识别角色时归为应用主机");

        HostInventory missingProcess = inventory(
                List.of(proc(303, "python3", "python3 /opt/testlab/tcp_hold.py listen 3306")),
                List.of(port(3306, 303, "python3")),
                List.of(pkg("mysql-server", "8.0.36")));
        assertTrue(MiddlewareDetector.detect(missingProcess).middleware().isEmpty(),
                "仅端口 3306 无 mysqld 进程不应识别为 MySQL");
    }

    @Test
    void keepsDetectionWithMissingVersion() {
        HostInventory inv = inventory(
                List.of(proc(101, "nginx", "nginx: master process /usr/sbin/nginx")),
                List.of(),
                List.of());

        MiddlewareDetection detection = only(MiddlewareDetector.detect(inv), MiddlewareType.NGINX);
        assertNull(detection.version());
        assertEquals("missing", detection.evidence().versionSource());
        assertNull(detection.evidence().versionPackage());
    }

    @Test
    void supportsMultipleInstancesWithDistinctInstanceKeys() {
        HostInventory inv = inventory(
                List.of(proc(201, "java", "/usr/bin/java -Dcatalina.base=/opt/tomcat-a"
                                + " -Dcatalina.version=9.0.30 -jar bootstrap.jar"),
                        proc(202, "java", "/usr/bin/java -Dcatalina.base=/opt/tomcat-b"
                                + " -Dcatalina.version=10.1.5 -jar bootstrap.jar")),
                List.of(port(8080, 201, "java"), port(8081, 202, "java")),
                List.of());

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        assertEquals(2, result.middleware().size());
        MiddlewareDetection first = result.middleware().get(0);
        MiddlewareDetection second = result.middleware().get(1);
        assertEquals("pid:201", first.instanceKey());
        assertEquals("9.0.30", first.version());
        assertEquals("/opt/tomcat-a", first.evidence().path());
        assertEquals(List.of(8080), first.evidence().ports());
        assertEquals("pid:202", second.instanceKey());
        assertEquals("10.1.5", second.version());
        assertEquals("/opt/tomcat-b", second.evidence().path());
        assertEquals(List.of(8081), second.evidence().ports());
    }

    @Test
    void deduplicatesSameTypeAndInstance() {
        HostInventory inv = inventory(
                List.of(proc(101, "nginx", "nginx: master"), proc(101, "NGINX", "nginx: master")),
                List.of(),
                List.of(pkg("nginx", "1.20.1")));

        MiddlewareDetector.Result result = MiddlewareDetector.detect(inv);

        assertEquals(1, result.middleware().size());
        assertEquals(MiddlewareType.NGINX, result.middleware().get(0).type());
    }

    @Test
    void infersCombinedRolesAndAppFallback() {
        HostInventory combined = new HostInventory(
                List.of(proc(101, "nginx", "nginx"), proc(300, "mysqld", "mysqld"),
                        proc(302, "redis-server", "redis-server")),
                List.of(port(3306, 300, "mysqld"), port(6379, 302, "redis-server")),
                List.of(pkg("nginx", "1.20.1"), pkg("mysql-server", "8.0.36"), pkg("redis-server", "6.2.7")),
                List.of(),
                List.of(new HostInventory.MountInfo("10.0.0.10:/data", "/mnt/nfs", "NFS4")),
                List.of(), List.of());
        assertEquals(List.of(HostRole.DATABASE, HostRole.CACHE, HostRole.FILE, HostRole.WEB),
                MiddlewareDetector.detect(combined).roles());

        HostInventory appOnly = new HostInventory(
                List.of(proc(1, "systemd", "systemd"), proc(101, "sshd", "sshd")),
                List.of(port(22, 101, "sshd")), List.of(), List.of(), List.of(), List.of(), List.of());
        assertEquals(List.of(HostRole.APP), MiddlewareDetector.detect(appOnly).roles());

        HostInventory fileService = new HostInventory(
                List.of(proc(400, "smbd", "smbd -F")), List.of(), List.of(),
                List.of(new HostInventory.ServiceInfo("smbd.service", "Samba SMB Daemon")), List.of(), List.of(),
                List.of());
        assertEquals(List.of(HostRole.FILE), MiddlewareDetector.detect(fileService).roles());

        assertEquals(List.of(), MiddlewareDetector.detect(HostInventory.empty()).roles(),
                "无运行时数据时不猜测角色");
    }
}
