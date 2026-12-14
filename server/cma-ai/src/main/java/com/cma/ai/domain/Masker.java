package com.cma.ai.domain;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 发往模型前脱敏，收到回答后还原；映射只保存在本次请求内（I-04） */
public final class Masker {

    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    private final Map<String, String> forward = new HashMap<>();
    private final Map<String, String> backward = new HashMap<>();
    private int ip, host;

    public String maskHost(String hostname) { return token(hostname, "H" + String.format("%03d", ++host)); }

    public String mask(String text) {
        Matcher m = IPV4.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, token(m.group(), "IP" + String.format("%03d", ++ip)));
        m.appendTail(sb);
        String out = sb.toString();
        for (var e : forward.entrySet()) if (!IPV4.matcher(e.getKey()).matches()) out = out.replace(e.getKey(), e.getValue());
        return out;
    }

    public String unmask(String text) {
        String out = text;
        for (var e : backward.entrySet()) out = out.replace(e.getKey(), e.getValue());
        return out;
    }

    private String token(String raw, String candidate) {
        String t = forward.get(raw);
        if (t != null) return t;
        forward.put(raw, candidate);
        backward.put(candidate, raw);
        return candidate;
    }
}
