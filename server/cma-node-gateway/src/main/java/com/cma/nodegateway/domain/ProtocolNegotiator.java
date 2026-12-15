package com.cma.nodegateway.domain;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 节点协议协商（架构 3.3）：节点在 Hello 中列出支持的协议版本，控制台按自身优先级选择一方共同支持的版本。
 * 控制台同时兼容当前与上一个协议版本时，把新版本放在 supported 列表前部即可。
 */
public final class ProtocolNegotiator {

    /** 当前节点协议版本（proto/cma/node/v1）。 */
    public static final String V1 = "cma.node.v1";

    private final List<String> supported;

    public ProtocolNegotiator(List<String> supported) {
        Objects.requireNonNull(supported, "supported");
        if (supported.isEmpty() || supported.stream().anyMatch(protocol -> protocol == null || protocol.isBlank())) {
            throw new IllegalArgumentException("supported protocols must be non-empty and not blank");
        }
        this.supported = List.copyOf(supported);
    }

    /** 仅支持当前版本 cma.node.v1。 */
    public static ProtocolNegotiator current() {
        return new ProtocolNegotiator(List.of(V1));
    }

    public List<String> supported() {
        return supported;
    }

    /** 返回双方共同支持且服务端优先级最高的协议；没有共同版本时返回空。 */
    public Optional<String> negotiate(List<String> offered) {
        if (offered == null || offered.isEmpty()) {
            return Optional.empty();
        }
        for (String protocol : supported) {
            if (offered.contains(protocol)) {
                return Optional.of(protocol);
            }
        }
        return Optional.empty();
    }
}
