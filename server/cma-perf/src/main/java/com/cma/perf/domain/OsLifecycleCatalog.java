package com.cma.perf.domain;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置操作系统生命周期表（随版本发布，读取 os-lifecycle.json，纯领域无 Spring 依赖）。
 * 覆盖 PRD 3.2.2 主流系统并支持常见别名与小版本前缀匹配。
 */
public final class OsLifecycleCatalog {

    private static final Pattern ENTRY_PATTERN = Pattern.compile(
            "\\{\\s*\"os\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"version\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"eol\"\\s*:\\s*\"([0-9]{4}-[0-9]{2}-[0-9]{2})\"\\s*}");
    private static final Pattern MAJOR_MINOR_PATTERN = Pattern.compile("([0-9]+\\.[0-9]+)");
    private static final Pattern MAJOR_PATTERN = Pattern.compile("([0-9]+)");

    private final Map<String, LocalDate> eolByKey;

    public OsLifecycleCatalog(Map<String, LocalDate> eolByKey) {
        this.eolByKey = Map.copyOf(eolByKey);
    }

    /** 加载内置资源文件 os-lifecycle.json */
    public static OsLifecycleCatalog loadDefault() {
        try (InputStream in = OsLifecycleCatalog.class.getClassLoader().getResourceAsStream("os-lifecycle.json")) {
            if (in == null) {
                throw new IllegalStateException("missing os-lifecycle.json resource");
            }
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parse(json);
        } catch (IOException e) {
            throw new IllegalStateException("failed to load os-lifecycle.json", e);
        }
    }

    public static OsLifecycleCatalog parse(String json) {
        Map<String, LocalDate> map = new HashMap<>();
        Matcher matcher = ENTRY_PATTERN.matcher(json);
        while (matcher.find()) {
            String os = normalizeOs(matcher.group(1));
            String ver = matcher.group(2).trim().toLowerCase(Locale.ROOT);
            LocalDate eol = LocalDate.parse(matcher.group(3));
            map.put(os + "|" + ver, eol);
        }
        if (map.isEmpty()) {
            throw new IllegalArgumentException("os-lifecycle.json contains no entries");
        }
        return new OsLifecycleCatalog(map);
    }

    public int size() {
        return eolByKey.size();
    }

    /** 查询 EOL 日期；未知系统返回 Optional.empty() */
    public Optional<LocalDate> findEolDate(String osName, String osVersion) {
        if (osName == null || osName.isBlank() || osVersion == null || osVersion.isBlank()) {
            return Optional.empty();
        }
        String os = normalizeOs(osName);
        String rawVer = osVersion.trim().toLowerCase(Locale.ROOT);
        String rawName = osName.trim().toLowerCase(Locale.ROOT);

        LocalDate exact = eolByKey.get(os + "|" + rawVer);
        if (exact != null) {
            return Optional.of(exact);
        }
        if ("windows server".equals(os)) {
            // 真实 Windows 采集数据：os_name=Caption（如 Microsoft Windows Server 2012 R2 Standard），
            // os_version=Version（如 6.3.9600 / 10.0.17763），年份在产品名中而非版本号中。
            for (String candidate : new String[]{"2008 r2", "2012 r2", "2016", "2019", "2022"}) {
                if (rawVer.contains(candidate) || rawName.contains(candidate)) {
                    return Optional.ofNullable(eolByKey.get(os + "|" + candidate));
                }
            }
        }
        if ("kylin".equals(os) && rawVer.contains("10")) {
            return Optional.ofNullable(eolByKey.get("kylin|v10"));
        }
        if ("uos".equals(os) && (rawVer.contains("20") || rawVer.contains("1050"))) {
            return Optional.ofNullable(eolByKey.get("uos|v20"));
        }
        Matcher mm = MAJOR_MINOR_PATTERN.matcher(rawVer);
        if (mm.find()) {
            LocalDate byMM = eolByKey.get(os + "|" + mm.group(1));
            if (byMM != null) {
                return Optional.of(byMM);
            }
        }
        Matcher maj = MAJOR_PATTERN.matcher(rawVer);
        if (maj.find()) {
            LocalDate byMaj = eolByKey.get(os + "|" + maj.group(1));
            if (byMaj != null) {
                return Optional.of(byMaj);
            }
        }
        return Optional.empty();
    }

    /** 判断是否已停止维护（EOL 日期 <= todayUtc） */
    public boolean isEndOfLife(String osName, String osVersion, LocalDate todayUtc) {
        return findEolDate(osName, osVersion)
                .map(eol -> !eol.isAfter(todayUtc))
                .orElse(false);
    }

    static String normalizeOs(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.contains("centos")) {
            return "centos";
        }
        if (s.contains("red hat") || s.contains("rhel")) {
            return "rhel";
        }
        if (s.contains("ubuntu")) {
            return "ubuntu";
        }
        if (s.contains("debian")) {
            return "debian";
        }
        if (s.contains("rocky")) {
            return "rocky";
        }
        if (s.contains("almalinux") || s.contains("alma linux") || s.startsWith("alma")) {
            return "alma";
        }
        if (s.contains("windows")) {
            return "windows server";
        }
        if (s.contains("openeuler")) {
            return "openeuler";
        }
        if (s.contains("kylin") || s.contains("麒麟")) {
            return "kylin";
        }
        if (s.contains("uos") || s.contains("uniontech") || s.contains("统信")) {
            return "uos";
        }
        return s;
    }
}
