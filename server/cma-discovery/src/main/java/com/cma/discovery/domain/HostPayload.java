package com.cma.discovery.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 主机采集结果 payload_json 的主字段提取（T2-08）：按 docs/protocol/node-v1.md 字段合同读取
 * system.hostname / system.os_name / system.os_version 与 resources.vcpu / resources.mem_bytes，
 * 供多来源合并按优先级取值。缺失或非法字段返回 null；解析失败时只保留记录自带的主机名。
 */
public final class HostPayload {

    private static final double BYTES_PER_GIB = 1024d * 1024d * 1024d;

    private HostPayload() {}

    /** 云 API 主机身份（cloud.provider / cloud.region / cloud.instance_id） */
    public record CloudIdentity(String provider, String region, String instanceId) {
    }

    /** 解析云 API 主机身份；非 cloud_api payload 或字段不全时返回 null */
    public static CloudIdentity parseCloudIdentity(String payloadJson, ObjectMapper mapper) {
        if (payloadJson == null || payloadJson.isBlank() || mapper == null) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(payloadJson);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode cloud = root.path("cloud");
            if (!cloud.isObject()) {
                return null;
            }
            String provider = trimmedText(cloud, "provider");
            String region = trimmedText(cloud, "region");
            String instanceId = trimmedText(cloud, "instance_id");
            if (provider == null || region == null || instanceId == null) {
                return null;
            }
            return new CloudIdentity(provider.toLowerCase(Locale.ROOT), region, instanceId);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /**
     * 解析云侧公网地址（cloud.public_ips，字符串数组）：键缺失或非对象返回 null（保持原值，兼容旧节点），
     * 空数组返回空列表（表达解绑清空）；逐项规范化为 IP 字面量，非法项丢弃、去重、保序。
     */
    public static List<String> parsePublicIps(String payloadJson, ObjectMapper mapper) {
        if (payloadJson == null || payloadJson.isBlank() || mapper == null) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(payloadJson);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode cloud = root.path("cloud");
            if (!cloud.isObject()) {
                return null;
            }
            JsonNode node = cloud.get("public_ips");
            if (node == null || node.isNull() || !node.isArray()) {
                return null;
            }
            List<String> ips = new ArrayList<>();
            for (JsonNode item : node) {
                if (item == null || !item.isTextual()) {
                    continue;
                }
                String value = item.asText().trim();
                if (!IpAddresses.isIpLiteral(value)) {
                    continue;
                }
                String normalized = IpAddresses.normalizeIp(value);
                if (normalized != null && !ips.contains(normalized)) {
                    ips.add(normalized);
                }
            }
            return ips;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String trimmedText(JsonNode parent, String field) {
        String value = text(parent, field);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static HostFields parse(String payloadJson, String fallbackHostname, ObjectMapper mapper) {
        String fallback = HostNames.normalize(fallbackHostname);
        if (payloadJson == null || payloadJson.isBlank() || mapper == null) {
            return HostFields.empty(fallback);
        }
        JsonNode root;
        try {
            root = mapper.readTree(payloadJson);
        } catch (JsonProcessingException e) {
            return HostFields.empty(fallback);
        }
        if (root == null || !root.isObject()) {
            return HostFields.empty(fallback);
        }
        JsonNode system = root.path("system");
        JsonNode resources = root.path("resources");
        String hostname = HostNames.normalize(text(system, "hostname"));
        if (hostname == null) {
            hostname = fallback;
        }
        return new HostFields(hostname,
                text(system, "os_name"),
                text(system, "os_version"),
                positiveInt(resources, "vcpu"),
                memGb(resources, "mem_bytes"));
    }

    private static String text(JsonNode parent, String field) {
        if (parent == null || !parent.isObject()) {
            return null;
        }
        JsonNode node = parent.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        return node.asText();
    }

    private static Integer positiveInt(JsonNode parent, String field) {
        if (parent == null || !parent.isObject()) {
            return null;
        }
        JsonNode node = parent.get(field);
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        int value = node.asInt();
        return value > 0 ? value : null;
    }

    private static Integer memGb(JsonNode parent, String field) {
        if (parent == null || !parent.isObject()) {
            return null;
        }
        JsonNode node = parent.get(field);
        if (node == null || node.isNull() || !node.isNumber()) {
            return null;
        }
        long bytes = node.asLong();
        if (bytes <= 0) {
            return null;
        }
        long gb = Math.round(bytes / BYTES_PER_GIB);
        if (gb < 1) {
            gb = 1;
        }
        if (gb > Integer.MAX_VALUE) {
            gb = Integer.MAX_VALUE;
        }
        return (int) gb;
    }
}
