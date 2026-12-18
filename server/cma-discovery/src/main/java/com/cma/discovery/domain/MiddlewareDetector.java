package com.cma.discovery.domain;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 中间件与数据库识别规则（T2-09，D-10，PRD 3.2.5）与主机角色推断。
 * <ul>
 *   <li>识别依据统一来自 host_snapshot 的进程、监听端口、软件包、服务与存储挂载，不额外执行版本命令；</li>
 *   <li>Web/中间件按进程名识别（Tomcat 要求 java 进程参数含 catalina，IIS 为 w3wp.exe）；</li>
 *   <li>数据库/缓存按「进程名 + 监听端口」同时满足识别（MySQL 3306、PostgreSQL 5432、Redis 6379、
 *       Oracle 1521、SQL Server 1433、MongoDB 27017），端口不符不识别；</li>
 *   <li>版本优先从快照软件包版本解析（Windows 为注册表软件项），Tomcat 另支持进程参数
 *       {@code -Dcatalina.version}，Oracle 另支持安装路径 {@code /product/<version>/}；版本缺失时仍输出识别结果，
 *       {@code version=null} 且 {@code versionSource=missing}；</li>
 *   <li>进程名大小写不敏感，进程名/路径按可执行文件名（去目录）归一化；同类型多实例按 pid（无 pid 时按进程名+参数）
 *       生成不同 instanceKey 分别输出；</li>
 *   <li>主机角色：数据库/缓存/Web 来自识别结果，文件来自 NFS/SMB/CIFS 挂载或文件服务进程/服务，
 *       有运行时数据但无上述角色时归为应用主机；无运行时数据时角色为空。</li>
 * </ul>
 */
public final class MiddlewareDetector {

    private static final int MAX_VERSION_LENGTH = 64;
    private static final int MAX_PACKAGE_LENGTH = 128;
    private static final int MAX_PROCESS_NAME_LENGTH = 128;
    private static final int MAX_ARGS_LENGTH = 512;
    private static final int MAX_PATH_LENGTH = 255;
    private static final int MAX_INSTANCE_KEY_LENGTH = 255;

    private static final Pattern CATALINA_VERSION =
            Pattern.compile("-Dcatalina\\.version=([^\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CATALINA_BASE =
            Pattern.compile("-Dcatalina\\.(?:base|home)=([^\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORACLE_PRODUCT_VERSION =
            Pattern.compile("(?i)[/\\\\]product[/\\\\](\\d+(?:\\.\\d+)*(?:[a-z])?)(?=[/\\\\]|$)");

    private MiddlewareDetector() {}

    /** 识别结果：中间件/数据库实例列表与推断的主机角色 */
    public record Result(List<MiddlewareDetection> middleware, List<HostRole> roles) {

        public Result {
            middleware = middleware == null ? List.of() : List.copyOf(middleware);
            roles = roles == null ? List.of() : List.copyOf(roles);
        }
    }

    public static Result detect(HostInventory inventory) {
        HostInventory inv = inventory == null ? HostInventory.empty() : inventory;
        List<MiddlewareDetection> found = new ArrayList<>();
        detectByProcess(inv, found, MiddlewareType.NGINX, Set.of("nginx"), PackageRule.NGINX);
        detectByProcess(inv, found, MiddlewareType.APACHE, Set.of("httpd", "apache2"), PackageRule.APACHE);
        detectTomcat(inv, found);
        detectByProcess(inv, found, MiddlewareType.IIS, Set.of("w3wp.exe", "w3wp"), PackageRule.IIS);
        detectByProcessAndPort(inv, found, MiddlewareType.MYSQL, Set.of("mysqld", "mysqld.exe"), 3306,
                PackageRule.MYSQL);
        detectByProcessAndPort(inv, found, MiddlewareType.POSTGRESQL, Set.of("postgres", "postgres.exe"), 5432,
                PackageRule.POSTGRESQL);
        detectByProcessAndPort(inv, found, MiddlewareType.REDIS, Set.of("redis-server", "redis-server.exe"), 6379,
                PackageRule.REDIS);
        detectOracle(inv, found);
        detectByProcessAndPort(inv, found, MiddlewareType.SQL_SERVER, Set.of("sqlservr.exe", "sqlservr"), 1433,
                PackageRule.SQL_SERVER);
        detectByProcessAndPort(inv, found, MiddlewareType.MONGODB, Set.of("mongod", "mongod.exe"), 27017,
                PackageRule.MONGODB);
        List<MiddlewareDetection> middleware = dedupe(found);
        return new Result(middleware, inferRoles(inv, middleware));
    }

    private static void detectByProcess(HostInventory inv, List<MiddlewareDetection> found, MiddlewareType type,
                                        Set<String> processNames, PackageRule rule) {
        for (HostInventory.ProcessInfo process : matchingProcesses(inv, processNames)) {
            PackageInfoHolder version = packageVersion(rule, inv.packages());
            MiddlewareEvidence evidence = new MiddlewareEvidence(
                    truncate(process.comm(), MAX_PROCESS_NAME_LENGTH),
                    pidOrNull(process),
                    truncate(process.args(), MAX_ARGS_LENGTH),
                    portsForProcess(inv, process),
                    version.versionSource(),
                    version.versionPackage(),
                    null);
            found.add(new MiddlewareDetection(type, version.version(), instanceKey(process), evidence));
        }
    }

    private static void detectByProcessAndPort(HostInventory inv, List<MiddlewareDetection> found,
                                               MiddlewareType type, Set<String> processNames, int requiredPort,
                                               PackageRule rule) {
        List<HostInventory.ProcessInfo> processes = matchingProcesses(inv, processNames);
        if (processes.isEmpty()) {
            return;
        }
        List<HostInventory.PortInfo> ports = tcpPorts(inv, requiredPort);
        if (ports.isEmpty()) {
            return;
        }
        PackageInfoHolder version = packageVersion(rule, inv.packages());
        for (HostInventory.ProcessInfo process : processes) {
            List<HostInventory.PortInfo> associated = associatedPorts(process, ports);
            MiddlewareEvidence evidence = new MiddlewareEvidence(
                    truncate(process.comm(), MAX_PROCESS_NAME_LENGTH),
                    pidOrNull(process),
                    truncate(process.args(), MAX_ARGS_LENGTH),
                    portNumbers(associated),
                    version.versionSource(),
                    version.versionPackage(),
                    null);
            found.add(new MiddlewareDetection(type, version.version(), instanceKey(process), evidence));
        }
    }

    private static void detectTomcat(HostInventory inv, List<MiddlewareDetection> found) {
        for (HostInventory.ProcessInfo process : inv.processes()) {
            String comm = normalizeExecutable(process.comm());
            if (!"java".equals(comm) && !"java.exe".equals(comm)) {
                continue;
            }
            String args = process.args();
            if (args == null || !args.toLowerCase(Locale.ROOT).contains("catalina")) {
                continue;
            }
            String path = firstGroup(CATALINA_BASE, args);
            String argVersion = firstGroup(CATALINA_VERSION, args);
            String version;
            String versionSource;
            String versionPackage;
            if (argVersion != null) {
                version = truncate(argVersion, MAX_VERSION_LENGTH);
                versionSource = "process_args";
                versionPackage = null;
            } else {
                PackageInfoHolder pkg = packageVersion(PackageRule.TOMCAT, inv.packages());
                version = pkg.version();
                versionSource = pkg.versionSource();
                versionPackage = pkg.versionPackage();
            }
            MiddlewareEvidence evidence = new MiddlewareEvidence(
                    truncate(process.comm(), MAX_PROCESS_NAME_LENGTH),
                    pidOrNull(process),
                    truncate(args, MAX_ARGS_LENGTH),
                    portsForProcess(inv, process),
                    versionSource,
                    versionPackage,
                    truncate(path, MAX_PATH_LENGTH));
            found.add(new MiddlewareDetection(MiddlewareType.TOMCAT, version, instanceKey(process), evidence));
        }
    }

    private static void detectOracle(HostInventory inv, List<MiddlewareDetection> found) {
        List<HostInventory.PortInfo> ports = tcpPorts(inv, 1521);
        if (ports.isEmpty()) {
            return;
        }
        for (HostInventory.ProcessInfo process : inv.processes()) {
            String comm = normalizeExecutable(process.comm());
            if (comm == null || !comm.startsWith("ora_pmon_")) {
                continue;
            }
            String args = process.args();
            PackageInfoHolder pkg = packageVersion(PackageRule.ORACLE, inv.packages());
            String pathVersion = oraclePathVersion(args);
            String version;
            String versionSource;
            String versionPackage;
            if (pkg.version() != null) {
                version = pkg.version();
                versionSource = pkg.versionSource();
                versionPackage = pkg.versionPackage();
            } else if (pathVersion != null) {
                version = truncate(pathVersion, MAX_VERSION_LENGTH);
                versionSource = "process_args_path";
                versionPackage = null;
            } else {
                version = null;
                versionSource = "missing";
                versionPackage = null;
            }
            MiddlewareEvidence evidence = new MiddlewareEvidence(
                    truncate(process.comm(), MAX_PROCESS_NAME_LENGTH),
                    pidOrNull(process),
                    truncate(args, MAX_ARGS_LENGTH),
                    portNumbers(associatedPorts(process, ports)),
                    versionSource,
                    versionPackage,
                    truncate(oracleHome(args), MAX_PATH_LENGTH));
            found.add(new MiddlewareDetection(MiddlewareType.ORACLE, version, instanceKey(process), evidence));
        }
    }

    private static List<HostRole> inferRoles(HostInventory inv, List<MiddlewareDetection> middleware) {
        if (!inv.hasData()) {
            return List.of();
        }
        EnumSet<HostRole> roles = EnumSet.noneOf(HostRole.class);
        for (MiddlewareDetection detection : middleware) {
            switch (detection.type().category()) {
                case DATABASE -> roles.add(HostRole.DATABASE);
                case CACHE -> roles.add(HostRole.CACHE);
                case WEB -> roles.add(HostRole.WEB);
                default -> { }
            }
        }
        if (hasFileService(inv)) {
            roles.add(HostRole.FILE);
        }
        if (roles.isEmpty()) {
            roles.add(HostRole.APP);
        }
        return List.copyOf(roles);
    }

    private static boolean hasFileService(HostInventory inv) {
        for (HostInventory.MountInfo mount : inv.mounts()) {
            String fstype = lower(mount.fstype());
            if (fstype != null && (fstype.startsWith("nfs") || fstype.startsWith("smb") || "cifs".equals(fstype))) {
                return true;
            }
        }
        for (HostInventory.ProcessInfo process : inv.processes()) {
            String comm = normalizeExecutable(process.comm());
            if ("nfsd".equals(comm) || "smbd".equals(comm) || "nmbd".equals(comm) || "samba".equals(comm)) {
                return true;
            }
        }
        for (HostInventory.ServiceInfo service : inv.services()) {
            String name = lower(service.name());
            if (name != null && (name.contains("nfs-server") || name.contains("smbd") || name.contains("samba")
                    || name.contains("nmbd"))) {
                return true;
            }
        }
        return false;
    }

    private static List<HostInventory.ProcessInfo> matchingProcesses(HostInventory inv, Set<String> processNames) {
        List<HostInventory.ProcessInfo> matched = new ArrayList<>();
        for (HostInventory.ProcessInfo process : inv.processes()) {
            String comm = normalizeExecutable(process.comm());
            if (comm != null && processNames.contains(comm)) {
                matched.add(process);
            }
        }
        return matched;
    }

    private static List<HostInventory.PortInfo> tcpPorts(HostInventory inv, int port) {
        List<HostInventory.PortInfo> matched = new ArrayList<>();
        for (HostInventory.PortInfo info : inv.listeningPorts()) {
            if (info.port() != port) {
                continue;
            }
            String protocol = lower(info.protocol());
            if (protocol == null || protocol.isEmpty() || protocol.startsWith("tcp")) {
                matched.add(info);
            }
        }
        return matched;
    }

    /** 端口归属：优先按 pid 精确配对；监听端口无 pid/进程信息时按端口匹配到该类型进程 */
    private static List<HostInventory.PortInfo> associatedPorts(HostInventory.ProcessInfo process,
                                                                List<HostInventory.PortInfo> ports) {
        if (process.pid() > 0) {
            List<HostInventory.PortInfo> owned = new ArrayList<>();
            for (HostInventory.PortInfo port : ports) {
                if (port.pid() == process.pid()) {
                    owned.add(port);
                }
            }
            if (!owned.isEmpty()) {
                return owned;
            }
        }
        return ports;
    }

    private static List<Integer> portsForProcess(HostInventory inv, HostInventory.ProcessInfo process) {
        String comm = normalizeExecutable(process.comm());
        List<Integer> ports = new ArrayList<>();
        for (HostInventory.PortInfo port : inv.listeningPorts()) {
            boolean pidMatch = process.pid() > 0 && port.pid() == process.pid();
            boolean nameMatch = port.pid() <= 0 && comm != null
                    && comm.equals(normalizeExecutable(port.process()));
            if ((pidMatch || nameMatch) && !ports.contains(port.port())) {
                ports.add(port.port());
            }
        }
        ports.sort(Integer::compareTo);
        return ports;
    }

    private static List<Integer> portNumbers(List<HostInventory.PortInfo> ports) {
        List<Integer> numbers = new ArrayList<>();
        for (HostInventory.PortInfo port : ports) {
            if (!numbers.contains(port.port())) {
                numbers.add(port.port());
            }
        }
        numbers.sort(Integer::compareTo);
        return numbers;
    }

    private static List<MiddlewareDetection> dedupe(List<MiddlewareDetection> detections) {
        Map<String, MiddlewareDetection> unique = new LinkedHashMap<>();
        for (MiddlewareDetection detection : detections) {
            String key = detection.type().code() + "|" + detection.instanceKey();
            unique.putIfAbsent(key, detection);
        }
        return List.copyOf(unique.values());
    }

    private static String instanceKey(HostInventory.ProcessInfo process) {
        if (process.pid() > 0) {
            return "pid:" + process.pid();
        }
        String comm = normalizeExecutable(process.comm());
        String args = process.args() == null ? "" : process.args().trim();
        return truncate((comm == null ? "unknown" : comm) + "|" + args, MAX_INSTANCE_KEY_LENGTH);
    }

    private static Integer pidOrNull(HostInventory.ProcessInfo process) {
        return process.pid() > 0 ? process.pid() : null;
    }

    private static String normalizeExecutable(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'));
        if (slash >= 0) {
            normalized = normalized.substring(slash + 1);
        }
        return normalized.isEmpty() ? null : normalized;
    }

    private static String lower(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstGroup(Pattern pattern, String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            String group = matcher.group(1);
            return group == null || group.isBlank() ? null : group.trim();
        }
        return null;
    }

    private static String oraclePathVersion(String args) {
        return firstGroup(ORACLE_PRODUCT_VERSION, args);
    }

    private static String oracleHome(String args) {
        if (args == null) {
            return null;
        }
        for (String token : args.trim().split("\\s+")) {
            String lower = token.toLowerCase(Locale.ROOT);
            if (lower.contains("/product/") || lower.contains("\\product\\")) {
                return token;
            }
        }
        return null;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static PackageInfoHolder packageVersion(PackageRule rule, List<HostInventory.PackageInfo> packages) {
        HostInventory.PackageInfo picked = rule.pick(packages);
        if (picked == null) {
            return new PackageInfoHolder(null, "missing", null);
        }
        return new PackageInfoHolder(truncate(picked.version(), MAX_VERSION_LENGTH), "package",
                truncate(picked.name(), MAX_PACKAGE_LENGTH));
    }

    private record PackageInfoHolder(String version, String versionSource, String versionPackage) {
    }

    /** 各类型对应的软件包名称匹配规则（按精确名 → 前缀优先，排除客户端/文档等无关包） */
    private enum PackageRule {
        NGINX(List.of("nginx"), List.of("nginx"), List.of()),
        APACHE(List.of("httpd", "apache2"), List.of("httpd", "apache2"), List.of()),
        TOMCAT(List.of("tomcat"), List.of("tomcat"), List.of("tomcat-docs", "tomcat-admin")),
        IIS(List.of("iis"), List.of("internet information services", "iis"), List.of()),
        MYSQL(List.of("mysqld", "mysql-server", "mysql-community-server"),
                List.of("mysql-server", "mysql-community-server", "mysqld"),
                List.of("mysql-client", "mysql-common", "mysql-community-client", "mysql-community-common",
                        "mysql-workbench", "mysql-shell")),
        POSTGRESQL(List.of("postgresql", "postgresql-server"), List.of("postgresql-server", "postgresql"),
                List.of("postgresql-client", "postgresql-common", "postgresql-contrib", "postgresql-devel",
                        "postgresql-libs", "postgresql-doc", "postgresql-pl", "postgresql-debuginfo")),
        REDIS(List.of("redis", "redis-server"), List.of("redis-server", "redis"),
                List.of("redis-tools", "redis-cli", "redis-doc")),
        ORACLE(List.of("oracle"), List.of("oracle"),
                List.of("oraclelinux", "oracle-java", "oracle-instantclient")),
        SQL_SERVER(List.of(), List.of("microsoft sql server"),
                List.of("management studio", "data tools", "report builder", "profiler",
                        "command line utilities")),
        MONGODB(List.of("mongodb", "mongodb-server", "mongodb-org", "mongodb-org-server"),
                List.of("mongodb-org-server", "mongodb-server", "mongodb"),
                List.of("mongodb-clients", "mongodb-shell", "mongodb-tools", "mongodb-org-shell",
                        "mongodb-org-tools", "mongodb-mongosh", "mongodb-database-tools"));

        private final List<String> exact;
        private final List<String> prefixes;
        private final List<String> excluded;

        PackageRule(List<String> exact, List<String> prefixes, List<String> excluded) {
            this.exact = exact;
            this.prefixes = prefixes;
            this.excluded = excluded;
        }

        HostInventory.PackageInfo pick(List<HostInventory.PackageInfo> packages) {
            for (String name : exact) {
                for (HostInventory.PackageInfo pkg : packages) {
                    if (name.equals(normalizePackageName(pkg.name())) && hasVersion(pkg)) {
                        return pkg;
                    }
                }
            }
            for (String prefix : prefixes) {
                for (HostInventory.PackageInfo pkg : packages) {
                    String normalized = normalizePackageName(pkg.name());
                    if (normalized == null || !normalized.startsWith(prefix) || !hasVersion(pkg)
                            || isExcluded(normalized)) {
                        continue;
                    }
                    return pkg;
                }
            }
            return null;
        }

        private boolean isExcluded(String normalizedName) {
            for (String ex : excluded) {
                if (normalizedName.contains(ex)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean hasVersion(HostInventory.PackageInfo pkg) {
            return pkg.version() != null && !pkg.version().isBlank();
        }

        private static String normalizePackageName(String name) {
            if (name == null) {
                return null;
            }
            String trimmed = name.trim().toLowerCase(Locale.ROOT);
            return trimmed.isEmpty() ? null : trimmed;
        }
    }
}
