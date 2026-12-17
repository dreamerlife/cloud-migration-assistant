package com.cma.discovery.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 主机采集结果 payload_json 的主字段提取（T2-08）：按 docs/protocol/node-v1.md 字段合同读取
 * system.hostname / system.os_name / system.os_version 与 resources.vcpu / resources.mem_bytes，
 * 供多来源合并按优先级取值。缺失或非法字段返回 null；解析失败时只保留记录自带的主机名。
 */
public final class HostPayload {

    private static final double BYTES_PER_GIB = 1024d * 1024d * 1024d;

    private HostPayload() {}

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
