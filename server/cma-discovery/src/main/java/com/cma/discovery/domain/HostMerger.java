package com.cma.discovery.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 主机多来源合并规则（T2-08，D-04 / 架构 6.4）：
 * <ul>
 *   <li>同一项目内按 IP 合并，IP 为空按主机名匹配（匹配由仓储完成）；</li>
 *   <li>字段按来源优先级取值：Agent &gt; 无代理（SSH/WinRM）&gt; 云 API &gt; 导入清单；</li>
 *   <li>逐字段在 {@code field_sources} 记录当前取值来源，所有贡献过的来源记入 {@code sources}；</li>
 *   <li>高优先级来源不被后续低优先级来源覆盖；同来源再次采集刷新字段值；字段为空时由任意来源补齐；</li>
 *   <li>原始采集结果始终保存在 {@code host_snapshot}，低优先级值不会丢失。</li>
 *   <li>{@code public_ips} 仅由 cloud_api 快照整体刷新（候选为 null 表示旧节点未上报，保持原值；空列表表示解绑清空），其余来源不修改。</li>
 * </ul>
 */
public final class HostMerger {

    public static final String FIELD_IP = "ip";
    public static final String FIELD_HOSTNAME = "hostname";
    public static final String FIELD_OS_NAME = "os_name";
    public static final String FIELD_OS_VERSION = "os_version";
    public static final String FIELD_VCPU = "vcpu";
    public static final String FIELD_MEM_GB = "mem_gb";

    private static final Comparator<HostSource> SOURCE_ORDER =
            Comparator.comparingInt(HostSource::priority).thenComparing(HostSource::code);

    private HostMerger() {}

    /** 待合并的单个来源记录：规范 IP（可为空）、提取后的字段与云侧公网地址（null 表示未上报，不刷新） */
    public record Candidate(String ip, HostFields fields, List<String> publicIps) {

        public Candidate {
            fields = fields == null ? HostFields.empty(null) : fields;
            publicIps = publicIps == null ? null : List.copyOf(publicIps);
        }

        public Candidate(String ip, HostFields fields) {
            this(ip, fields, null);
        }
    }

    /** 合并后的主机字段、来源列表、逐字段来源与云侧公网地址 */
    public record Merged(String ip, String hostname, String osName, String osVersion, Integer vcpu, Integer memGb,
                         List<HostSource> sources, Map<String, String> fieldSources, List<String> publicIps) {
    }

    public static Merged merge(Host existing, HostSource source, Candidate incoming) {
        if (source == null) {
            throw new IllegalArgumentException("source is required");
        }
        Candidate candidate = incoming == null ? new Candidate(null, HostFields.empty(null)) : incoming;
        HostFields fields = candidate.fields();
        Map<String, String> fieldSources = new TreeMap<>();
        if (existing != null) {
            fieldSources.putAll(existing.fieldSources());
        }

        // IP 是主机身份，同字段一样按来源优先级记录取值来源（值相同时仅更新来源）
        String ip = pick(FIELD_IP, existing == null ? null : existing.ip(), candidate.ip(), source, fieldSources);
        String hostname = pick(FIELD_HOSTNAME, existing == null ? null : existing.hostname(), fields.hostname(),
                source, fieldSources);
        String osName = pick(FIELD_OS_NAME, existing == null ? null : existing.osName(), fields.osName(),
                source, fieldSources);
        String osVersion = pick(FIELD_OS_VERSION, existing == null ? null : existing.osVersion(),
                fields.osVersion(), source, fieldSources);
        Integer vcpu = pick(FIELD_VCPU, existing == null ? null : existing.vcpu(), fields.vcpu(),
                source, fieldSources);
        Integer memGb = pick(FIELD_MEM_GB, existing == null ? null : existing.memGb(), fields.memGb(),
                source, fieldSources);

        List<HostSource> sources = new ArrayList<>();
        if (existing != null) {
            sources.addAll(existing.sources());
        }
        sources.add(source);
        List<HostSource> mergedSources = sources.stream().distinct().sorted(SOURCE_ORDER).toList();
        // 公网地址只认云 API 快照：整体替换；键缺失（null）保持原值；非云来源不修改
        List<String> publicIps = source == HostSource.CLOUD_API && candidate.publicIps() != null
                ? candidate.publicIps()
                : existing == null ? List.of() : existing.publicIps();
        return new Merged(ip, hostname, osName, osVersion, vcpu, memGb, mergedSources,
                Collections.unmodifiableMap(fieldSources), publicIps);
    }

    private static <T> T pick(String field, T current, T incoming, HostSource source,
                              Map<String, String> fieldSources) {
        if (incoming == null) {
            return current;
        }
        String currentSourceCode = fieldSources.get(field);
        if (current == null || currentSourceCode == null) {
            fieldSources.put(field, source.code());
            return incoming;
        }
        HostSource currentSource = HostSource.parse(currentSourceCode).orElse(null);
        if (currentSource == null || source.priority() < currentSource.priority() || source == currentSource) {
            fieldSources.put(field, source.code());
            return incoming;
        }
        return current;
    }
}
