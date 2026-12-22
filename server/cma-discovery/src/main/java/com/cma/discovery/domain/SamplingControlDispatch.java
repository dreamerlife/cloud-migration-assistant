package com.cma.discovery.domain;

import java.util.List;
import java.util.Map;

/** 下发给节点的单主机采样控制内容（对应协议 SamplingControl；不含任何凭据明文）。 */
public record SamplingControlDispatch(String samplingId, long revision, String projectId, String hostId,
                                      String target, String method, String credentialAlias,
                                      List<CollectTaskJumpHost> jumpHosts, Map<String, String> credentialVersions,
                                      String operator, long startedAt, long expiresAt, long issuedAt,
                                      long authorizedUntil, String stopReason) {

    public SamplingControlDispatch {
        jumpHosts = jumpHosts == null ? List.of() : List.copyOf(jumpHosts);
        credentialVersions = credentialVersions == null ? Map.of() : Map.copyOf(credentialVersions);
    }
}
